package com.chaflow.client.service;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class CallSignalSenderTest {
    private static final String OFFER = "{\"type\":\"offer\",\"sdp\":\"v=0\\r\\n\"}";
    private static final String ICE = "{\"candidate\":\"\"}";

    @Test void signalingIsOrderedAndDoesNotWaitForBlockedMessengerWork() throws Exception {
        var events = new LinkedBlockingQueue<String>();
        var release = new CountDownLatch(1);
        var occupied = new CountDownLatch(1);
        try (var messengerIo = Executors.newSingleThreadExecutor();
             var sender = new CallSignalSender(id -> id == 42,
                     (id, type, payload) -> events.add(type), (id, error) -> fail(error))) {
            messengerIo.submit(() -> {
                occupied.countDown();
                try { release.await(); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(occupied.await(2, TimeUnit.SECONDS));
                sender.send(42, OFFER);
                sender.send(42, ICE);
                assertEquals("OFFER", events.poll(2, TimeUnit.SECONDS));
                assertEquals("ICE_CANDIDATE", events.poll(2, TimeUnit.SECONDS));
                assertEquals(1, release.getCount(), "Messenger work is still blocked.");
            } finally { release.countDown(); }
        }
    }

    @Test void transportFailureIsReportedOnceWithoutRetryingSdp() throws Exception {
        var errors = new LinkedBlockingQueue<Exception>();
        var types = new LinkedBlockingQueue<String>();
        try (var sender = new CallSignalSender(id -> true, (id, type, payload) -> {
            types.add(type);
            if (type.equals("OFFER")) throw new java.net.SocketTimeoutException();
        }, (id, error) -> errors.add(error))) {
            sender.send(42, OFFER);
            sender.send(42, ICE);
            assertInstanceOf(java.net.SocketTimeoutException.class, errors.poll(2, TimeUnit.SECONDS));
            assertEquals("OFFER", types.poll(2, TimeUnit.SECONDS));
            assertEquals("ICE_CANDIDATE", types.poll(2, TimeUnit.SECONDS));
            assertTrue(types.isEmpty());
        }
    }

    @Test void queuedSignalsAreDiscardedAfterHangupAndClose() throws Exception {
        var active = new AtomicBoolean(true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var sent = new CopyOnWriteArrayList<String>();
        var sender = new CallSignalSender(id -> active.get(), (id, type, payload) -> {
            entered.countDown();
            try { release.await(); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IOException(error); }
            sent.add(type);
            finished.countDown();
        }, (id, error) -> fail(error));
        try {
            sender.send(42, OFFER);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            sender.send(42, ICE);
            active.set(false);
            release.countDown();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            sender.close();
            sender.send(42, OFFER);
            assertEquals(List.of("OFFER"), sent);
        } finally { release.countDown(); sender.close(); }
    }
}
