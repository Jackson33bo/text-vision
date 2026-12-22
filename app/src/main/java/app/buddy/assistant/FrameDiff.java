package app.buddy.assistant;

import java.nio.ByteBuffer;

/**
 * Has the screen changed? Compares a grid of raw RGBA pixels before anything is turned into a bitmap or a JPEG, so an
 * unchanged frame costs neither. Plain Java, tested on the JVM (see tests/).
 */
final class FrameDiff {
    /** Every STEP-th pixel of every STEP-th row: fine enough that a changed line of text is seen. */
    private static final int STEP = 6;
    /** A colour channel must move by more than this: less is dithering. */
    private static final int TOLERANCE = 6;

    private FrameDiff() {}

    static byte[] sample(ByteBuffer pixels, int width, int height, int pixelStride, int rowStride) {
        byte[] out = new byte[((width + STEP - 1) / STEP) * ((height + STEP - 1) / STEP) * 3];
        int i = 0, limit = pixels.limit();
        for (int y = 0; y < height; y += STEP) {
            for (int x = 0; x < width; x += STEP) {
                int at = y * rowStride + x * pixelStride;
                if (at + 2 >= limit) return out;
                out[i++] = pixels.get(at);
                out[i++] = pixels.get(at + 1);
                out[i++] = pixels.get(at + 2);
            }
        }
        return out;
    }

    static boolean changed(byte[] before, byte[] after) {
        if (before == null || after == null || before.length != after.length) return true;
        for (int i = 0; i < before.length; i++) {
            if (Math.abs((before[i] & 0xff) - (after[i] & 0xff)) > TOLERANCE) return true;
        }
        return false;
    }
}
