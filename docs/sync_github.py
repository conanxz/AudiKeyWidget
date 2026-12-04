# -*- coding: utf-8 -*-
"""GitHub 被 DNS 污染无法 git push，用 GitHub API 按 git data 协议同步本地源码到远端。
用法:
  python docs/sync_github.py --dry-run   # 只列差异
  python docs/sync_github.py             # 创建 blob/tree/commit 并更新 main
"""
import os, sys, json, base64, hashlib, subprocess, urllib.request, urllib.error

REPO = "conanxz/AudiKeyWidget"
TOKEN_FILE = ".github_token"  # 从 git credential 取，不落盘

def get_token():
    p = subprocess.run(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
                       capture_output=True, text=True)
    for line in p.stdout.splitlines():
        if line.startswith("password="):
            return line.split("=", 1)[1]
    raise SystemExit("无法获取 GitHub token")

def api(method, path, body=None, token=None, raw=False):
    url = "https://api.github.com" + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Accept", "application/vnd.github+json")
    if data: req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            out = r.read()
            return out if raw else (json.loads(out) if out else None)
    except urllib.error.HTTPError as e:
        raise SystemExit(f"API {method} {path} 失败: {e.code} {e.read().decode()[:300]}")

def git_blob_sha(content):
    h = hashlib.sha1()
    h.update(b"blob " + str(len(content)).encode() + b"\0")
    h.update(content)
    return h.hexdigest()

def main():
    dry = "--dry-run" in sys.argv
    token = get_token()
    ref = api("GET", f"/repos/{REPO}/git/ref/heads/main", token=token)
    head_sha = ref["object"]["sha"]
    remote_commit = api("GET", f"/repos/{REPO}/git/commits/{head_sha}", token=token)
    base_tree = remote_commit["tree"]["sha"]
    remote_tree = api("GET", f"/repos/{REPO}/git/trees/{base_tree}?recursive=1", token=token)
    remote = {e["path"]: e["sha"] for e in remote_tree["tree"] if e["type"] == "blob"}

    local = subprocess.run(["git", "ls-files"], capture_output=True, text=True).stdout.splitlines()
    changes = []  # (path, sha, content) ; sha=None 表示删除
    new_blobs = []
    for path in local:
        if not os.path.isfile(path): continue
        with open(path, "rb") as f: content = f.read()
        sha = git_blob_sha(content)
        if remote.get(path) != sha:
            changes.append((path, sha, content))
            remote.pop(path, None)  # 标记已处理

    # 远端有、本地无：本地刻意不跟踪的保留，其余视为已删除（如改包名后的旧目录）
    KEEP = {"app/libs_xposed.jar", "local.properties"}
    leftovers = set(remote) - set(local)
    deletions = leftovers - KEEP
    kept = leftovers & KEEP

    print(f"远端 commit: {head_sha[:8]}  tree: {base_tree[:8]}")
    print(f"本地 tracked: {len(local)}  变更: {len(changes)}  删除: {len(deletions)}  保留: {len(kept)}")
    for path, sha, content in changes:
        print(f"  [{'NEW' if path not in remote else 'MOD'}] {path}  ({len(content)}B, {sha[:8]})")
    for p in sorted(deletions): print(f"  [DEL] {p}")
    for p in sorted(kept): print(f"  [保留] {p}")
    if dry: return

    if not changes and not deletions:
        print("无变更"); return

    # 1. 上传变更文件为 blob
    tree_entries = []
    for path, sha, content in changes:
        r = api("POST", f"/repos/{REPO}/git/blobs",
                {"content": base64.b64encode(content).decode(), "encoding": "base64"}, token)
        tree_entries.append({"path": path, "mode": "100644", "type": "blob", "sha": r["sha"]})
        print("blob", path, r["sha"][:8])
    # 1b. 删除项：sha=None 表示从 tree 移除
    for path in deletions:
        tree_entries.append({"path": path, "mode": "100644", "type": "blob", "sha": None})
        print("del", path)

    # 2. 建新 tree（基于远端 tree，只覆盖变更文件）
    new_tree = api("POST", f"/repos/{REPO}/git/trees",
                   {"base_tree": base_tree, "tree": tree_entries}, token)
    # 3. 建 commit（消息从命令行参数取，默认中性描述；不含敏感词）
    message = sys.argv[sys.argv.index("--msg") + 1] if "--msg" in sys.argv and len(sys.argv) > sys.argv.index("--msg") + 1 \
        else "feat: custom widget background and adjustable panel opacity (1.8.0)"
    commit = api("POST", f"/repos/{REPO}/git/commits",
                 {"message": message,
                  "tree": new_tree["sha"], "parents": [head_sha]}, token)
    # 4. 更新 main
    api("PATCH", f"/repos/{REPO}/git/refs/heads/main",
        {"sha": commit["sha"], "force": False}, token)
    print("已同步! 新 commit:", commit["sha"])

if __name__ == "__main__":
    main()
