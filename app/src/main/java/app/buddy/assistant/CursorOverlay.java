package app.buddy.assistant;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * A simple mouse-like cursor overlay (purple/blue gradient, no border/ornaments).
 * Buddy moves it to show where it is interacting on screen.
 */
final class CursorOverlay {
    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager.LayoutParams lp;
    private CursorView view;
    private boolean shown;
    private final Runnable hideRunnable = this::hide;

    CursorOverlay(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    void showAt(float x, float y) {
        main.post(() -> showAtMain(x, y));
    }

    void showAtMain(float x, float y) {
        if (wm == null) return;
        int size = dp(28);
        if (view == null) {
            view = new CursorView(ctx);
            lp = new WindowManager.LayoutParams(
                    size, size + dp(6),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
        }
        lp.x = Math.max(0, Math.round(x));
        lp.y = Math.max(0, Math.round(y));
        try {
            if (!shown) {
                wm.addView(view, lp);
                shown = true;
            } else {
                wm.updateViewLayout(view, lp);
            }
        } catch (Exception ignored) {
            shown = false;
        }
        view.setAlpha(1f);
        main.removeCallbacks(hideRunnable);
        main.postDelayed(hideRunnable, 1800);
    }

    void hide() {
        main.post(() -> {
            main.removeCallbacks(hideRunnable);
            if (!shown || view == null) return;
            try { wm.removeView(view); } catch (Exception ignored) {}
            shown = false;
        });
    }

    void tapPulse() {
        main.post(() -> {
            if (view == null || !shown) return;
            view.animate().cancel();
            view.setScaleX(0.82f);
            view.setScaleY(0.82f);
            view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
        });
    }

    private int dp(int n) {
        float d = ctx.getResources().getDisplayMetrics().density;
        return Math.round(n * d);
    }

    static final class CursorView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CursorView(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            path.reset();
            // Normal pointer arrow shape (tip at top-left)
            float pad = w * 0.06f;
            float left = pad;
            float top = pad;
            float right = w * 0.78f;
            float bottom = h * 0.82f;
            float midX = w * 0.40f;
            float midY = h * 0.62f;
            float tailLeft = w * 0.34f;
            float tailRight = w * 0.52f;
            float tailBottom = h - pad;

            path.moveTo(left, top);
            path.lineTo(left, bottom);
            path.lineTo(midX, midY);
            path.lineTo(tailLeft, tailBottom);
            path.lineTo(tailRight, tailBottom * 0.98f);
            path.lineTo(midX + (tailRight - tailLeft) * 0.55f, midY - h * 0.03f);
            path.lineTo(right, midY - h * 0.03f);
            path.close();

            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, 0, w, h,
                    0xFF7C4DFF, 0xFF00B0FF, Shader.TileMode.CLAMP)); // purple -> blue
            // No stroke/border on purpose.
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawPath(path, paint);
        }
    }
}
