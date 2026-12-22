package app.buddy.assistant;

/** Does a finger's path pass through a rectangle? Plain Java, tested on the JVM (see tests/). */
final class StrokeHit {
    private StrokeHit() {}

    static boolean crosses(java.util.List<float[]> points, float left, float top, float right, float bottom) {
        float[] prev = null;
        for (float[] p : points) {
            if (prev == null) prev = p;
            float dx = p[0] - prev[0], dy = p[1] - prev[1];
            int steps = Math.max(1, (int) (Math.max(Math.abs(dx), Math.abs(dy)) / 8));
            for (int i = 0; i <= steps; i++) {
                float x = prev[0] + dx * i / steps, y = prev[1] + dy * i / steps;
                if (x >= left && x <= right && y >= top && y <= bottom) return true;
            }
            prev = p;
        }
        return false;
    }
}
