package com.chaflow.client.service;

import dev.onvoid.webrtc.RTCStatsReport;
import dev.onvoid.webrtc.RTCStatsType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Numeric RTP allowlist: never export SDP, track IDs, candidate addresses or credentials. */
final class CallMediaDiagnostics {
    private CallMediaDiagnostics() { }

    static List<String> rtp(RTCStatsReport report) {
        List<String> result = new ArrayList<>();
        for (var stat : report.getStats().values()) {
            if (stat.getType() != RTCStatsType.INBOUND_RTP && stat.getType() != RTCStatsType.OUTBOUND_RTP) continue;
            Map<String, Object> values = stat.getAttributes();
            if (!"video".equals(values.getOrDefault("kind", values.get("mediaType")))) continue;
            StringBuilder line = new StringBuilder(stat.getType().name());
            for (String key : List.of("packetsReceived", "packetsSent", "bytesReceived", "bytesSent",
                    "framesReceived", "framesDecoded", "framesEncoded", "framesSent", "packetsLost")) {
                if (values.get(key) instanceof Number count) line.append(' ').append(key).append('=').append(count);
            }
            result.add(line.toString());
        }
        return List.copyOf(result);
    }
}
