package com.chaflow.client;

import com.chaflow.client.service.CallMediaSession;
import dev.onvoid.webrtc.RTCIceCandidate;
import dev.onvoid.webrtc.RTCSessionDescription;
import dev.onvoid.webrtc.RTCSdpType;
import dev.onvoid.webrtc.client.SignalMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CallMediaSignalTest {
    @Test void routesNativeIceCandidateAndEndOfCandidates() {
        var candidate = SignalMessage.of(new RTCIceCandidate(
                "0", 0, "candidate:1 1 udp 2122260223 192.0.2.1 5000 typ host"));
        assertEquals("ICE_CANDIDATE", CallMediaSession.signalType(candidate.toJson()));
        assertEquals("ICE_CANDIDATE", CallMediaSession.signalType(SignalMessage.endOfCandidates().toJson()));
    }

    @Test void routesNativeSdpAndRejectsUnknownSignals() {
        var offer = SignalMessage.of(new RTCSessionDescription(RTCSdpType.OFFER, "v=0\r\n"));
        var answer = SignalMessage.of(new RTCSessionDescription(RTCSdpType.ANSWER, "v=0\r\n"));
        assertEquals("OFFER", CallMediaSession.signalType(offer.toJson()));
        assertEquals("ANSWER", CallMediaSession.signalType(answer.toJson()));
        assertThrows(IllegalArgumentException.class, () -> CallMediaSession.signalType("{\"type\":\"unknown\"}"));
    }

    /** Signaling validation only: none of these cases establishes a native ICE transport. */
    @ParameterizedTest(name = "Invalid ICE signaling envelope: {index}")
    @ValueSource(strings = {
            "{",
            "[]",
            "{}",
            "{\"candidate\":42}",
            "{\"candidate\":\"candidate:1 1 udp 1 127.0.0.1 9 typ host\",\"sdpMLineIndex\":-1}",
            "{\"candidate\":\"candidate:1 1 udp 1 127.0.0.1 9 typ host\",\"sdpMLineIndex\":65536}"
    })
    void rejectsMalformedIceSignalingBeforeItCanBeRelayed(String payload) {
        assertThrows(IllegalArgumentException.class, () -> CallMediaSession.signalType(payload));
    }
}
