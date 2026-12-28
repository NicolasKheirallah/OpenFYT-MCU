package org.openfyt.companion;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Reads a value on its own thread and handles it on the main thread, again and again.
 * Each service instance has one loop. Its state is not shared, because Android can start a new
 * instance while a read of the old one is still running. Without Android classes, for the tests.
 */
final class PollLoop {
    interface Main { void post(Runnable task, long delayMs); }

    private final Main main;
    private final IntSupplier read;
    private final IntConsumer handle;
    private final long intervalMs;
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private boolean started;                     // Only used on the main thread.
    private volatile boolean stopped;

    PollLoop(Main main, IntSupplier read, IntConsumer handle, long intervalMs) {
        this.main = main;
        this.read = read;
        this.handle = handle;
        this.intervalMs = intervalMs;
    }

    /** Has no effect on a loop that runs already or was stopped. */
    void start() {
        if (started || stopped) return;
        started = true;
        poll();
    }

    void stop() {
        stopped = true;
        reader.shutdown();
    }

    private void poll() {
        if (stopped) return;
        reader.execute(() -> {
            int value = read.getAsInt();
            main.post(() -> {
                if (stopped) return;
                handle.accept(value);
                main.post(this::poll, intervalMs);
            }, 0);
        });
    }

    /**
     * Single schedule for F2 snapshot polling and UI freshness (AIP-022). Normal cadence is
     * used while telemetry is idle; fast cadence only while a transient state such as reverse
     * ducking is armed. Both cadences share one freshness deadline so the dashboard and audio
     * screen expire together when the link goes quiet.
     */
    static final class SnapshotSchedule {
        private final long normalMs, fastMs, freshMs;
        private long lastMs = Long.MIN_VALUE;

        SnapshotSchedule(long normalMs, long fastMs, long freshMs) {
            this.normalMs = normalMs;
            this.fastMs = fastMs;
            this.freshMs = freshMs;
        }

        long interval(boolean fast) { return fast ? fastMs : normalMs; }

        boolean due(long now, boolean fast) {
            return lastMs == Long.MIN_VALUE || now - lastMs >= interval(fast);
        }

        void mark(long now) { lastMs = now; }

        boolean fresh(long now) {
            long age = now - lastMs;
            return lastMs != Long.MIN_VALUE && age >= 0 && age < freshMs;
        }

        void invalidate() { lastMs = Long.MIN_VALUE; }
    }
}
