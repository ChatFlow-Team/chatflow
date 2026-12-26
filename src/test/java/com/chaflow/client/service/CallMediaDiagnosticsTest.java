package com.chaflow.client.service;

import dev.onvoid.webrtc.RTCStats;
import dev.onvoid.webrtc.RTCStatsReport;
import dev.onvoid.webrtc.RTCStatsType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallMediaDiagnosticsTest {
    private static final class Stat extends RTCStats {
        Stat(RTCStatsType type, Map<String, Object> values) { super(0, type, "private-track-id", values); }
    }
    private static final class Report extends RTCStatsReport {
        Report(Map<String, RTCStats> stats) { super(stats, 0); }
    }

    @Test void reportsVideoRtpNumbersWithoutLeakingRawStatsOrAudio() {
        var video = new Stat(RTCStatsType.INBOUND_RTP, Map.of("kind", "video",
                "packetsReceived", 12L, "framesDecoded", 3L, "bytesReceived", 1000L,
                "sdp", "private-sdp", "address", "private-address", "codecId", "private-codec-id"));
        var audio = new Stat(RTCStatsType.INBOUND_RTP, Map.of("kind", "audio", "packetsReceived", 99L));
        var candidate = new Stat(RTCStatsType.LOCAL_CANDIDATE, Map.of("address", "private-address"));
        var lines = CallMediaDiagnostics.rtp(new Report(Map.of("video", video, "audio", audio, "candidate", candidate)));
        assertEquals(1, lines.size());
        assertEquals("INBOUND_RTP packetsReceived=12 bytesReceived=1000 framesDecoded=3", lines.getFirst());
        assertFalse(lines.toString().contains("private"));
    }

    @Test void supportsLegacyMediaTypeAndIgnoresNonNumericCounters() {
        var stat = new Stat(RTCStatsType.OUTBOUND_RTP, Map.of("mediaType", "video", "packetsSent", 20L,
                "framesEncoded", "untrusted-text"));
        assertEquals(List.of("OUTBOUND_RTP packetsSent=20"),
                CallMediaDiagnostics.rtp(new Report(Map.of("out", stat))));
    }
}
