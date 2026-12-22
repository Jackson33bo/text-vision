package app.buddy.assistant;

/**
 * "Something on screen changed": fed by the accessibility events (BuddyService.onAccessibilityEvent), awaited by the
 * phone tools instead of fixed pauses. Every wait has a time limit, so an app that sends no events is only slower,
 * never stuck. Plain Java (no Android classes), so it is tested on the JVM (see tests/).
 */
final class UiSignal {
    private long count;
    private long lastAt;

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** An event arrived. */
    synchronized void ping() {
        count++;
        lastAt = now();
        notifyAll();
    }

    /** How many events so far: take it before looking or acting, then wait for more. */
    synchronized long mark() {
        return count;
    }

    /** Waits until an event after mark, at most maxMs. True if one came. */
    synchronized boolean awaitAfter(long mark, long maxMs) throws InterruptedException {
        long end = now() + maxMs, left;
        while (count <= mark && (left = end - now()) > 0) wait(left);
        return count > mark;
    }

    /**
     * Waits until no event has arrived for quietMs, counted from the later of "since" (now) and the last event; at most
     * maxMs, for screens that never stop (a spinner, a video).
     */
    synchronized void awaitQuiet(long quietMs, long maxMs) throws InterruptedException {
        long since = now(), end = since + maxMs;
        while (true) {
            long t = now();
            long left = Math.min(Math.max(since, lastAt) + quietMs - t, end - t);
            if (left <= 0) return;
            wait(left);
        }
    }

    /** After an action whose effect can't be read: its first event (at most firstMs), then quiet. */
    void awaitSettled(long mark, long firstMs, long quietMs, long maxMs) throws InterruptedException {
        if (awaitAfter(mark, firstMs)) awaitQuiet(quietMs, maxMs);
    }
}
