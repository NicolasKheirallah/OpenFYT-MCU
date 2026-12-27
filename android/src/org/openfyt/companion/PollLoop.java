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
}
