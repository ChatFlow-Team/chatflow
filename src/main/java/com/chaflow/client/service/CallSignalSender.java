package com.chaflow.client.service;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.LongPredicate;

/** Ordered call signaling, isolated from the messenger/file-transfer executor. No retries of SDP. */
public final class CallSignalSender implements AutoCloseable {
    @FunctionalInterface public interface Transport {
        void send(long callId, String type, String payload) throws IOException;
    }

    private static final System.Logger LOG = System.getLogger("com.chaflow.calls.signaling");
    private final ExecutorService worker = Executors.newSingleThreadExecutor(action -> {
        Thread thread = new Thread(action, "chatflow-call-signaling");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean();
    private final LongPredicate active;
    private final Transport transport;
    private final BiConsumer<Long, Exception> failed;

    public CallSignalSender(LongPredicate active, Transport transport, BiConsumer<Long, Exception> failed) {
        this.active = active;
        this.transport = transport;
        this.failed = failed;
    }

    public void send(long callId, String payload) {
        if (closed.get() || !active.test(callId)) return;
        String type = CallMediaSession.signalType(payload);
        long queuedAt = System.nanoTime();
        try {
            worker.submit(() -> {
                if (closed.get() || !active.test(callId)) return;
                long started = System.nanoTime();
                LOG.log(System.Logger.Level.INFO, "call={0} send {1}; queueMs={2}",
                        callId, type, (started - queuedAt) / 1_000_000);
                try {
                    transport.send(callId, type, payload);
                    LOG.log(System.Logger.Level.INFO, "call={0} sent {1}; transportMs={2}",
                            callId, type, (System.nanoTime() - started) / 1_000_000);
                } catch (Exception error) {
                    LOG.log(System.Logger.Level.WARNING, "call={0} send {1} failed: {2}",
                            callId, type, error.getClass().getSimpleName());
                    if (!closed.get() && active.test(callId)) failed.accept(callId, error);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Closing races with the native signaling callback.
        }
    }

    @Override public void close() {
        closed.set(true);
        worker.shutdownNow();
    }
}
