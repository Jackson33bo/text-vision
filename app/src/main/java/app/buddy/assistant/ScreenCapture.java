package app.buddy.assistant;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Screen capture via MediaProjection (official Android API). Used so Buddy can "see" the screen
 * when the user has granted screen-capture permission. Falls back handled by caller.
 */
final class ScreenCapture {
    interface Callback {
        void onReady();
        void onDenied();
    }

    private static final Object LOCK = new Object();
    private static MediaProjection projection;
    private static VirtualDisplay virtualDisplay;
    private static ImageReader reader;
    private static int width;
    private static int height;
    private static int density;
    private static Handler main = new Handler(Looper.getMainLooper());
    private static int resultCode;
    private static Intent resultData;

    private ScreenCapture() {}

    static boolean hasPermission() {
        synchronized (LOCK) {
            return projection != null && reader != null;
        }
    }

    private static final String PREF = "screen_capture";
    private static final String KEY_CONSENT = "consent";

    static boolean hasSavedConsent() {
        synchronized (LOCK) {
            if (resultData != null && resultCode == Activity.RESULT_OK) return true;
        }
        return false;
    }

    static boolean wasGrantedBefore(Context c) {
        try { return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_CONSENT, false); }
        catch (Exception e) { return false; }
    }

    static void request(Activity a, int requestCode) {
        MediaProjectionManager mpm = (MediaProjectionManager) a.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) return;
        a.startActivityForResult(mpm.createScreenCaptureIntent(), requestCode);
    }

    static void onPermissionResult(Context c, int code, Intent data) {
        if (code != Activity.RESULT_OK || data == null) {
            stop();
            return;
        }
        Context app = c.getApplicationContext();
        synchronized (LOCK) {
            resultCode = code;
            resultData = (Intent) data.clone();
        }
        try { app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_CONSENT, true).apply(); } catch (Exception ignored) {}
        startProjection(app);
    }

    static boolean ensureStarted(Context c) {
        synchronized (LOCK) {
            if (projection != null && reader != null) return true;
            if (resultData == null || resultCode != Activity.RESULT_OK) return false;
        }
        startProjection(c.getApplicationContext());
        synchronized (LOCK) {
            return projection != null && reader != null;
        }
    }

    private static void startProjection(Context app) {
        stop();
        MediaProjectionManager mpm = (MediaProjectionManager) app.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) return;
        Intent data;
        int code;
        synchronized (LOCK) {
            data = resultData == null ? null : (Intent) resultData.clone();
            code = resultCode;
        }
        if (data == null || code != Activity.RESULT_OK) return;
        MediaProjection p;
        try {
            p = mpm.getMediaProjection(code, data);
        } catch (Exception e) {
            return;
        }
        if (p == null) return;

        DisplayMetrics dm = realMetrics(app);
        width = Math.max(320, dm.widthPixels);
        height = Math.max(480, dm.heightPixels);
        density = dm.densityDpi;

        // Cap size to keep memory sane on Realme C33 / 4GB RAM
        int maxShort = 1080;
        int shortSide = Math.min(width, height);
        if (shortSide > maxShort) {
            float scale = (float) maxShort / shortSide;
            width = Math.max(320, Math.round(width * scale));
            height = Math.max(480, Math.round(height * scale));
        }

        ImageReader ir = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        VirtualDisplay vd;
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                p.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() { stop(); }
                }, main);
            } else {
                p.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() { stop(); }
                }, main);
            }
            vd = p.createVirtualDisplay("buddy-capture", width, height, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.getSurface(), null, main);
        } catch (Exception e) {
            try { ir.close(); } catch (Exception ignored) {}
            try { p.stop(); } catch (Exception ignored) {}
            return;
        }
        synchronized (LOCK) {
            projection = p;
            virtualDisplay = vd;
            reader = ir;
        }
    }

    static byte[] captureJpeg(int quality) {
        return captureJpeg(quality, 0);
    }

    /**
     * Capture the screen as JPEG. maxShort (px) downscales the long side proportionally for
     * continuous/live vision to save memory and battery; 0 keeps the capture resolution.
     */
    static byte[] captureJpeg(int quality, int maxShort) {
        return captureJpeg(quality, maxShort, null);
    }

    /** Sees a frame's raw pixels first; false: not worth encoding. */
    interface FrameFilter {
        boolean accept(ByteBuffer pixels, int width, int height, int pixelStride, int rowStride);
    }

    static byte[] captureJpeg(int quality, int maxShort, FrameFilter filter) {
        ImageReader ir;
        int w;
        int h;
        synchronized (LOCK) {
            ir = reader;
            w = width;
            h = height;
        }
        if (ir == null) return null;
        Image image = null;
        try {
            // acquire latest; if none, wait briefly for a frame
            image = ir.acquireLatestImage();
            if (image == null) {
                try { Thread.sleep(150); } catch (InterruptedException ignored) {}
                image = ir.acquireLatestImage();
            }
            if (image == null) return null;
            Image.Plane[] planes = image.getPlanes();
            if (planes.length == 0) return null;
            ByteBuffer buffer = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            if (filter != null && !filter.accept(buffer, w, h, pixelStride, rowStride)) return null;
            int rowPadding = rowStride - pixelStride * w;
            int bmpWidth = w + rowPadding / Math.max(1, pixelStride);
            Bitmap bmp = Bitmap.createBitmap(bmpWidth, h, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buffer);
            Bitmap cropped = (bmpWidth == w) ? bmp : Bitmap.createBitmap(bmp, 0, 0, w, h);
            Bitmap outBmp = cropped;
            if (maxShort > 0) {
                int shortSide = Math.min(cropped.getWidth(), cropped.getHeight());
                if (shortSide > maxShort) {
                    float scale = (float) maxShort / shortSide;
                    int sw = Math.max(1, Math.round(cropped.getWidth() * scale));
                    int sh = Math.max(1, Math.round(cropped.getHeight() * scale));
                    outBmp = Bitmap.createScaledBitmap(cropped, sw, sh, true);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            outBmp.compress(Bitmap.CompressFormat.JPEG, Math.max(40, Math.min(95, quality)), out);
            if (outBmp != cropped) outBmp.recycle();
            if (cropped != bmp) cropped.recycle();
            if (bmp != cropped) bmp.recycle();
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (image != null) try { image.close(); } catch (Exception ignored) {}
        }
    }

    static int width() {
        synchronized (LOCK) { return width; }
    }

    static int height() {
        synchronized (LOCK) { return height; }
    }

    static Bitmap captureBitmap() {
        byte[] jpg = captureJpeg(90);
        if (jpg == null) return null;
        return android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
    }

    static void stop() {
        VirtualDisplay vd;
        ImageReader ir;
        MediaProjection p;
        synchronized (LOCK) {
            vd = virtualDisplay;
            ir = reader;
            p = projection;
            virtualDisplay = null;
            reader = null;
            projection = null;
        }
        if (vd != null) try { vd.release(); } catch (Exception ignored) {}
        if (ir != null) try { ir.close(); } catch (Exception ignored) {}
        if (p != null) try { p.stop(); } catch (Exception ignored) {}
    }

    private static DisplayMetrics realMetrics(Context c) {
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Rect b = wm.getCurrentWindowMetrics().getBounds();
                dm.widthPixels = b.width();
                dm.heightPixels = b.height();
                dm.densityDpi = c.getResources().getConfiguration().densityDpi;
            } else {
                wm.getDefaultDisplay().getRealMetrics(dm);
            }
        } else {
            dm = c.getResources().getDisplayMetrics();
        }
        return dm;
    }
}
