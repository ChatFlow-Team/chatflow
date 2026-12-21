package com.chaflow.client.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallSignalBufferTest {
    @Test void incomingOfferAndIceSurviveUntilAcceptResponseInitializesActiveCall() {
        var inbox = new CallSignalBuffer();
        inbox.expectIncoming(42);
        // activeCallId is still -1 while CALL_ACCEPT is outstanding.
        assertTrue(inbox.offer(42, "offer"));
        assertTrue(inbox.offer(42, "ice"));
        assertFalse(inbox.activate(42));
        assertEquals(List.of("offer", "ice"), inbox.drain(42));
        assertTrue(inbox.drain(42).isEmpty());
    }

    @Test void outgoingAcceptanceAndSignalsSurviveUntilStartResponseRevealsCallId() {
        var inbox = new CallSignalBuffer();
        inbox.beginOutgoing();
        inbox.acceptedBeforeStart(42);
        assertTrue(inbox.offer(42, "answer"));
        assertTrue(inbox.offer(42, "ice"));
        assertTrue(inbox.activate(42));
        assertEquals(List.of("answer", "ice"), inbox.drain(42));
        assertFalse(inbox.activate(42), "Acceptance is consumed once.");
    }

    @Test void unrelatedAndEndedCallsCannotPolluteTheNextSession() {
        var inbox = new CallSignalBuffer();
        assertFalse(inbox.offer(42, "unsolicited"));
        inbox.beginOutgoing();
        inbox.acceptedBeforeStart(99);
        assertTrue(inbox.offer(99, "other-call"));
        assertFalse(inbox.activate(42));
        assertTrue(inbox.drain(42).isEmpty());
        assertFalse(inbox.offer(99, "late"));
        inbox.clear();
        assertFalse(inbox.offer(42, "ended"));
        inbox.expectIncoming(43);
        assertTrue(inbox.drain(43).isEmpty());
    }

    @Test void bufferingIsBoundedAndCancellationDropsAllPendingMessages() {
        var inbox = new CallSignalBuffer();
        inbox.expectIncoming(42);
        assertFalse(inbox.offer(42, null));
        assertFalse(inbox.offer(42, " "));
        for (int i = 0; i < 256; i++) assertTrue(inbox.offer(42, "ice-" + i));
        assertFalse(inbox.offer(42, "overflow"));
        assertTrue(inbox.drain(99).isEmpty());
        inbox.clear();
        inbox.expectIncoming(43);
        assertTrue(inbox.offer(43, "offer"));
        assertEquals(List.of("offer"), inbox.drain(43));
    }
}
