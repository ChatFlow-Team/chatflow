package com.chaflow.client.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import dev.onvoid.webrtc.client.javafx.VideoView;
import javafx.application.Platform;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns the native WebRTC runtime, local media tracks and the remote JavaFX video view. */
public final class CallMediaSession implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final WebRtc rtc;
    private final Peer peer;
    private final VideoView remoteVideo = new VideoView();
    private final VideoView localPreview = new VideoView();
    private final Consumer<String> signalSender;
    private volatile boolean closed;

    public CallMediaSession(boolean video, boolean polite,
                            Consumer<String> signalSender,
                            Consumer<String> stateListener) {
        this.signalSender = Objects.requireNonNull(signalSender);
        Objects.requireNonNull(stateListener);

        rtc = WebRtc.builder()
                .eventExecutor(Platform::runLater)
                .build();

        peer = rtc.createPeer(PeerOptions.builder()
                .iceServer(System.getProperty("chaflow.webrtc.iceServer", "stun:stun.l.google.com:19302"))
                .polite(polite)
                .signaling(message -> this.signalSender.accept(message.toJson()))
                .build());

        peer.addTrack(rtc.media().microphone());
        if (video) {
            var camera = rtc.media().camera();
            camera.onFrame(localPreview);
            peer.addTrack(camera);
        }

        peer.onTrack(track -> {
            if (track.isVideo()) track.asVideo().onFrame(remoteVideo);
        });
        peer.onStateChange(state -> stateListener.accept(state.toString()));
    }

    public VideoView remoteVideo() { return remoteVideo; }
    public VideoView localPreview() { return localPreview; }

    /** Accepts only the JSON signaling messages emitted by webrtc-java. */
    public void receive(String payload) {
        if (closed || payload == null || payload.isBlank()) return;
        peer.signal(SignalMessage.fromJson(payload));
    }

    /** Maps a native signaling message to the server's strict signal enum. */
    public static String signalType(String payload) {
        try {
            JsonNode root = JSON.readTree(payload);
            String type = root.path("type").asText("").toLowerCase(Locale.ROOT);
            return switch (type) {
                case "offer" -> "OFFER";
                case "answer" -> "ANSWER";
                case "candidate", "ice_candidate", "ice-candidate" -> "ICE_CANDIDATE";
                default -> throw new IllegalArgumentException("Type de signal WebRTC inconnu : " + type);
            };
        } catch (Exception error) {
            if (error instanceof IllegalArgumentException illegal) throw illegal;
            throw new IllegalArgumentException("Signal WebRTC invalide.", error);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        peer.close();
        rtc.close();
    }
}
