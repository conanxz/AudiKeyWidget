package io.github.conanxz.audikeywidget;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 自定义背景图工具。
 *
 * 流程：相册选图 -> 压缩到最大边 900px 存应用私有目录 -> 各小部件读取 Bitmap 渲染。
 * 一张图通用浅/深、4×2/2×2 四款；没设自定义图时各款式继续用自带的 a4l_bg(_dark)。
 *
 * 用文件而非 SharedPreferences 存原图：SP 不适合放大二进制；
 * 用 setImageViewBitmap 而非 content Uri：省去 FileProvider + 跨进程授权，最稳。
 */
public final class BgImageUtil {
    private BgImageUtil() {}

    private static final String BG_FILE = "custom_bg.png";
    private static final int TARGET_MAX_SIDE = 900;

    // 进程内缓存：换图/恢复默认时同步刷新；进程被杀后自动从文件重建
    private static Bitmap sCache;

    public static File bgFile(Context c) {
        return new File(c.getFilesDir(), BG_FILE);
    }

    public static boolean hasCustom(Context c) {
        return bgFile(c).exists();
    }

    /** 读取背景 Bitmap；没有自定义图返回 null（调用方回退到布局自带图） */
    public static Bitmap get(Context c) {
        if (sCache != null && !sCache.isRecycled()) return sCache;
        File f = bgFile(c);
        if (!f.exists()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = sampleOf(Math.max(o.outWidth, o.outHeight));
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            sCache = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            return sCache;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从相册 Uri 读取、压缩、持久化；返回是否成功 */
    public static boolean save(Context c, Uri uri) {
        if (uri == null) return false;
        try {
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) return false;
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, probe);
            in.close();
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return false;

            int sample = sampleOf(Math.max(probe.outWidth, probe.outHeight));
            in = c.getContentResolver().openInputStream(uri);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap bm = BitmapFactory.decodeStream(in, null, o);
            in.close();
            if (bm == null) return false;

            File tmp = new File(c.getFilesDir(), BG_FILE + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            // PNG 无损：原图已降采样，再二次 JPEG 只会糊；PNG 体积在 widget 可传范围内
            bm.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.flush();
            out.close();
            File dst = bgFile(c);
            if (dst.exists() && !dst.delete()) return false;
            if (!tmp.renameTo(dst)) return false;

            if (sCache != null && !sCache.isRecycled()) sCache.recycle();
            sCache = bm;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 恢复默认：删自定义图 + 清缓存 */
    public static void clear(Context c) {
        File f = bgFile(c);
        if (f.exists()) f.delete();
        if (sCache != null && !sCache.isRecycled()) sCache.recycle();
        sCache = null;
    }

    /** 相册选图（GET_CONTENT 兼容性最好；读完即转存私有文件，不需要持久授权） */
    public static Intent pickIntent() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return i;
    }

    private static int sampleOf(int maxSide) {
        int sample = 1;
        while (maxSide / sample > TARGET_MAX_SIDE) sample *= 2;
        return sample;
    }
}
