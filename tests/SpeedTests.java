package app.buddy.assistant;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests of the plain-Java parts of the speed work: tests/run.sh */
public class SpeedTests {
    private static int failed, passed;

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else failed++;
        System.out.println((ok ? "ok   " : "FAIL ") + name);
    }

    private static long ms(long since) {
        return (System.nanoTime() - since) / 1_000_000;
    }

    private static Thread later(long after, Runnable r) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(after);
            } catch (InterruptedException e) {
                return;
            }
            r.run();
        });
        t.start();
        return t;
    }

    public static void main(String[] args) throws Exception {
        signal();
        queue();
        frames();
        strokes();
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void signal() throws Exception {
        UiSignal s = new UiSignal();
        long mark = s.mark(), t = System.nanoTime();
        check("no event: gives up at the limit", !s.awaitAfter(mark, 100) && ms(t) >= 95);

        mark = s.mark();
        t = System.nanoTime();
        later(50, s::ping);
        check("event wakes the wait early", s.awaitAfter(mark, 2000) && ms(t) < 500);

        mark = s.mark();
        s.ping();
        t = System.nanoTime();
        check("event between mark and wait is not lost", s.awaitAfter(mark, 2000) && ms(t) < 50);

        t = System.nanoTime();
        s.awaitQuiet(150, 2000);
        check("quiet screen settles after the quiet time", ms(t) >= 145 && ms(t) < 500);

        AtomicBoolean stop = new AtomicBoolean();
        Thread noisy = new Thread(() -> {
            while (!stop.get()) {
                s.ping();
                try {
                    Thread.sleep(30);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        noisy.start();
        t = System.nanoTime();
        s.awaitQuiet(150, 400);
        check("a screen that never stops is cut at the maximum", ms(t) >= 395 && ms(t) < 800);
        stop.set(true);
        noisy.join();

        t = System.nanoTime();
        s.awaitSettled(s.mark(), 100, 150, 1000);
        check("settle without events costs only the first wait", ms(t) >= 95 && ms(t) < 300);
    }

    private static void queue() throws Exception {
        ActionQueue q = new ActionQueue();
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger inside = new AtomicInteger(), most = new AtomicInteger();
        check("free screen: turn at once", q.acquire(0, 1000, () -> null, "busy") == null);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int n = i;
            Thread t = new Thread(() -> {
                try {
                    if (q.acquire(0, 5000, () -> null, "busy") != null) return;
                    try {
                        most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        order.add(n);
                        Thread.sleep(10);
                        inside.decrementAndGet();
                    } finally {
                        q.release(0);
                    }
                } catch (InterruptedException ignored) {
                }
            });
            ts.add(t);
            t.start();
            Thread.sleep(30); // arrive in this order
        }
        check("another screen doesn't wait", onThread(() -> {
            String r = q.acquire(7, 100, () -> null, "busy");
            if (r == null) q.release(7);
            return r;
        }) == null);
        check("reentrant for do_steps", q.acquire(0, 100, () -> null, "busy") == null);
        q.release(0);
        check("nobody gets in while held", order.isEmpty());
        q.release(0);
        for (Thread t : ts) t.join();
        check("first come, first served " + order, order.equals(Arrays.asList(0, 1, 2, 3, 4, 5)));
        check("never two at once", most.get() == 1);

        q.acquire(0, 100, () -> null, "busy");
        long t0 = System.nanoTime();
        check("gives up when told (a card came up)", "card".equals(onThread(() -> q.acquire(0, 5000, () -> "card", "busy")))
                && ms(t0) < 1000);
        check("gives up after the limit", "busy".equals(onThread(() -> q.acquire(0, 300, () -> null, "busy"))));
        q.release(0);
        check("usable after giving up", onThread(() -> {
            String r = q.acquire(0, 100, () -> null, "busy");
            if (r == null) q.release(0);
            return r;
        }) == null);
    }

    interface Call {
        String run() throws InterruptedException;
    }

    private static String onThread(Call c) throws InterruptedException {
        String[] out = {"(did not finish)"};
        Thread t = new Thread(() -> {
            try {
                out[0] = c.run();
            } catch (InterruptedException e) {
                out[0] = "interrupted";
            }
        });
        t.start();
        t.join(8000);
        return out[0];
    }

    private static void frames() {
        int w = 720, h = 1600, stride = w * 4 + 16; // with row padding, as ImageReader gives it
        ByteBuffer a = ByteBuffer.allocate(stride * h), b = ByteBuffer.allocate(stride * h);
        byte[] first = FrameDiff.sample(a, w, h, 4, stride);
        check("same frame: unchanged", !FrameDiff.changed(first, FrameDiff.sample(b, w, h, 4, stride)));
        check("no earlier frame: changed", FrameDiff.changed(null, first));
        for (int y = 800; y < 812; y++) for (int x = 300; x < 312; x++) b.put(y * stride + x * 4, (byte) 200);
        check("a 12 px square changing is seen", FrameDiff.changed(first, FrameDiff.sample(b, w, h, 4, stride)));
    }

    private static void strokes() {
        List<float[]> tap = Collections.singletonList(new float[]{500, 500});
        check("tap away from the bubble", !StrokeHit.crosses(tap, 0, 0, 100, 100));
        check("tap on the bubble", StrokeHit.crosses(tap, 450, 450, 550, 550));
        check("swipe across the bubble", StrokeHit.crosses(Arrays.asList(new float[]{0, 500}, new float[]{1000, 500}),
                450, 450, 550, 550));
    }
}
