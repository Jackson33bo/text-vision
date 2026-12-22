package app.buddy.assistant;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * One queue per screen (display): actions that arrive together (agents send tool calls in parallel, each on its own
 * thread) run one after another, first come first served, so one gesture never cancels another and a sequence keeps
 * its order. Reentrant: do_steps and routines call other actions. Plain Java, tested on the JVM (see tests/).
 */
final class ActionQueue {
    private final ConcurrentHashMap<Integer, ReentrantLock> screens = new ConcurrentHashMap<>();

    private ReentrantLock of(int screen) {
        return screens.computeIfAbsent(screen, k -> new ReentrantLock(true));
    }

    /**
     * Waits for this thread's turn, at most maxMs. giveUp is asked while waiting: a non-null answer stops the wait.
     * Null when the turn is ours (release it in a finally), else why not.
     */
    String acquire(int screen, long maxMs, Supplier<String> giveUp, String busy) throws InterruptedException {
        ReentrantLock l = of(screen);
        if (l.isHeldByCurrentThread()) {
            l.lock();
            return null;
        }
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs);
        // one timed wait in slices would lose the place in the fair queue, so the waiter stays queued and a watcher
        // interrupts it when there is a reason to give up
        final Thread me = Thread.currentThread();
        final String[] why = {null};
        final Object guard = new Object();
        final boolean[] waiting = {true};
        Thread watch = new Thread(() -> {
            try {
                while (true) {
                    Thread.sleep(100);
                    String reason = System.nanoTime() >= end ? busy : giveUp.get();
                    synchronized (guard) {
                        if (!waiting[0]) return;
                        if (reason != null) {
                            why[0] = reason;
                            me.interrupt();
                            return;
                        }
                    }
                }
            } catch (InterruptedException ignored) {
            }
        }, "buddy-queue");
        // free and nobody ahead: no watcher needed (the timed tryLock honours fairness, unlike tryLock())
        if (l.tryLock(0, TimeUnit.NANOSECONDS)) return null;
        watch.setDaemon(true);
        watch.start();
        boolean got = false;
        try {
            l.lockInterruptibly();
            got = true;
        } catch (InterruptedException e) {
            synchronized (guard) {
                if (why[0] == null) throw e;
            }
        } finally {
            synchronized (guard) {
                waiting[0] = false;
                if (why[0] != null) Thread.interrupted(); // our own watcher's interrupt, used up
            }
            watch.interrupt();
        }
        if (got && why[0] != null) { // the reason came as the turn did: it wins
            l.unlock();
            return why[0];
        }
        return got ? null : why[0];
    }

    void release(int screen) {
        of(screen).unlock();
    }
}
