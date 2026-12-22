package app.buddy.assistant;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Continuous hybrid screen vision while Live mode is active.
 * Captures periodically through MediaProjection (visual) and combines with Accessibility context.
 * Uses cheap change detection to avoid sending unchanged frames to the AI.
 */
final class LiveVision {
    /** Capture cadence while Live is active. */
    private static final long INTERVAL_MS = 500;
    /** Small enough for vision models and memory, large enough to read UI. */
    private static final int MAX_SHORT = 720;
    private static final int JPEG_QUALITY = 55;
    private static final long MIN_GAP_MS = 350;
    /** Force-refresh a frame for the AI at least this often, even if "unchanged". */
    private static final long FORCE_FRAME_MS = 8000;

    private static final Object LOCK = new Object();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static boolean active;
    private static boolean capturing;
    private static long lastCaptureAt;
    private static long lastMeaningfulAt;
    private static File frameFile;
    private static int frameW;
    private static int frameH;
    private static long frameAt;
    private static byte[] lastSignature;
    private static volatile Context appCtx;

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Context app = app();
            if (app == null) return;
            capture(app);
        }
    };

    private LiveVision() {}

    static void start(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        if (!Prefs.visionEnabled(app)) {
            stop();
            return;
        }
        synchronized (LOCK) {
            if (active) return;
            active = true;
            appCtx = app;
            lastCaptureAt = 0;
            lastMeaningfulAt = 0;
            lastSignature = null;
        }
        // Foreground service shows the required capture indicator and keeps MediaProjection alive.
        if (ScreenCapture.hasPermission() || ScreenCapture.hasSavedConsent() || ScreenCapture.wasGrantedBefore(app)) {
            try { CaptureService.start(app); } catch (Exception ignored) {}
        }
        try { ScreenCapture.ensureStarted(app); } catch (Exception ignored) {}
        schedule(250);
        CodexLive.log("live vision: started");
    }

    static void stop() {
        Context app;
        synchronized (LOCK) {
            if (!active) return;
            active = false;
            capturing = false;
            app = appCtx;
            appCtx = null;
        }
        main.removeCallbacks(tick);
        // Stop the continuous capture loop and capture indicator when leaving Live mode.
        if (app != null) {
            try { CaptureService.stop(app); } catch (Exception ignored) {}
        }
        CodexLive.log("live vision: stopped");
    }

    static boolean active() {
        synchronized (LOCK) { return active; }
    }

    /** Latest meaningful captured frame as a file path (JPEG), or null if none yet / not active. */
    static String latestFramePath() {
        synchronized (LOCK) {
            if (!active || frameFile == null || !frameFile.isFile() || frameFile.length() <= 0) return null;
            return frameFile.getAbsolutePath();
        }
    }

    /** A short hybrid-vision description for the model, including screen size for coordinate mapping. */
    static String describe() {
        if (!active()) return null;
        String acc = accessibilityContext();
        synchronized (LOCK) {
            if (!active) return null;
            int sw = ScreenCapture.width();
            int sh = ScreenCapture.height();
            if (sw <= 0 || sh <= 0) { sw = frameW; sh = frameH; }
            String size = (sw > 0 && sh > 0) ? (sw + "x" + sh + " px") : "unknown size";
            long age = frameAt > 0 ? Math.max(0, SystemClock.elapsedRealtime() - frameAt) : -1;
            StringBuilder b = new StringBuilder();
            b.append("Live hybrid vision is active (real screen ").append(size).append(").");
            b.append(" Source A: periodic MediaProjection capture (every 500ms, analyzed only when visual changes are relevant).");
            b.append(" Source B: AccessibilityService (real-time UI tree/events; use read_screen/tools for precise elements).");
            if (age >= 0) b.append(" Latest visual frame age: ").append(age).append(" ms.");
            if (!acc.isEmpty()) b.append(" Accessibility focus: ").append(acc).append(".");
            Context c = app();
            VisionMemory.Snapshot snap = VisionMemory.get();
            if (snap.hasDescription()) {
                int max = c != null ? Prefs.visionMaxChars(c) : 1800;
                b.append("\n\n").append(VisionMemory.promptBlock(max));
            } else {
                b.append(" Vision engine has no textual description yet; use read_screen for UI details or screenshot for raw image.");
            }
            b.append("\nUse both sources together: vision for canvas/games/graphics/animations; accessibility for actionable UI.");
            b.append(" To interact, use phone tools with real screen coordinates (tap/swipe/etc) and keep the cursor/actions on real targets.");
            return b.toString();
        }
    }

    static void poke() {
        synchronized (LOCK) { if (!active) return; }
        schedule(0);
    }

    private static Context app() {
        synchronized (LOCK) { return appCtx; }
    }

    private static void schedule(long delay) {
        main.removeCallbacks(tick);
        main.postDelayed(tick, Math.max(0, delay));
    }

    private static void scheduleNext() {
        synchronized (LOCK) {
            if (!active) return;
        }
        main.postDelayed(tick, INTERVAL_MS);
    }

    private static void capture(final Context app) {
        final long now = SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (!active || capturing) {
                if (active) scheduleNext();
                return;
            }
            if (now - lastCaptureAt < MIN_GAP_MS) {
                scheduleNext();
                return;
            }
            capturing = true;
            lastCaptureAt = now;
        }
        io.execute(() -> {
            try {
                if (!ScreenCapture.hasPermission()) ScreenCapture.ensureStarted(app);
                if (!ScreenCapture.hasPermission()) return;
                if (!BuddyService.screenOn(app)) return; // a dark screen has nothing to see
                final byte[][] sig = {null};
                final boolean[] state = {false, false}; // changed, force
                // decided on the raw pixels: an unchanged frame is never turned into a bitmap or a JPEG
                byte[] jpg = ScreenCapture.captureJpeg(JPEG_QUALITY, MAX_SHORT, (pixels, w, h, pixelStride, rowStride) -> {
                    sig[0] = FrameDiff.sample(pixels, w, h, pixelStride, rowStride);
                    synchronized (LOCK) {
                        state[0] = FrameDiff.changed(lastSignature, sig[0]);
                        state[1] = (now - lastMeaningfulAt) > FORCE_FRAME_MS || frameFile == null;
                    }
                    return state[0] || state[1];
                });
                if (jpg == null || jpg.length == 0) return;
                boolean changed = state[0];
                boolean force = state[1];

                File dir = new File(app.getCacheDir(), "live_vision");
                if (!dir.isDirectory()) dir.mkdirs();
                File f = new File(dir, "frame.jpg");
                FileOutputStream out = new FileOutputStream(f, false);
                try { out.write(jpg); } finally { try { out.close(); } catch (Exception ignored) {} }
                int sw;
                int sh;
                synchronized (LOCK) {
                    frameFile = f;
                    frameW = ScreenCapture.width();
                    frameH = ScreenCapture.height();
                    frameAt = SystemClock.elapsedRealtime();
                    lastSignature = sig[0];
                    if (changed || force) lastMeaningfulAt = frameAt;
                    sw = frameW;
                    sh = frameH;
                }
                if (Prefs.visionEnabled(app)) {
                    VisionEngine.submit(app, jpg, sw, sh, force || changed);
                } else {
                    VisionMemory.clear();
                }
            } catch (Throwable t) {
                try { CodexLive.log("live vision: capture failed: " + t); } catch (Exception ignored) {}
            } finally {
                synchronized (LOCK) { capturing = false; }
                scheduleNext();
            }
        });
    }

    /** Lightweight accessibility context (no heavy dump) to combine with visual capture. */
    private static String accessibilityContext() {
        try {
            BuddyService svc = BuddyService.get();
            if (svc == null) return "";
            android.view.accessibility.AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root == null) return "";
            try {
                CharSequence pkg = root.getPackageName();
                CharSequence cls = root.getClassName();
                String p = pkg == null ? "" : pkg.toString();
                String c = cls == null ? "" : cls.toString();
                if (p.isEmpty() && c.isEmpty()) return "";
                if (c.isEmpty()) return p;
                if (p.isEmpty()) return c;
                return p + " / " + c;
            } finally {
                try { root.recycle(); } catch (Exception ignored) {}
            }
        } catch (Throwable ignored) {
            return "";
        }
    }
}
