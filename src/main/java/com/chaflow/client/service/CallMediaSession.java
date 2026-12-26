package com.chaflow.client.service;

import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.LocalTrack;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import dev.onvoid.webrtc.client.Subscription;
import dev.onvoid.webrtc.client.javafx.VideoView;
import javafx.application.Platform;

import java.util.Objects;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Owns the native WebRTC runtime, local media tracks and the remote JavaFX video view. */
public final class CallMediaSession implements AutoCloseable {
    private final WebRtc rtc;
    private final Peer peer;
    private final VideoView remoteVideo = new VideoView();
    private final VideoView localPreview = new VideoView();
    private final Consumer<String> signalSender;
    private final LocalTrack microphoneTrack;
    private final LocalTrack cameraTrack;
    private volatile boolean closed;
    private Subscription statistics;
    private static final System.Logger LOG = System.getLogger("com.chaflow.calls.media");
    private static final AtomicLong SESSIONS = new AtomicLong();
    private final long diagnosticId = SESSIONS.incrementAndGet();
    private final AtomicLong localFrames = new AtomicLong();
    private final AtomicLong remoteFrames = new AtomicLong();
    private final boolean diagnostics = Boolean.parseBoolean(System.getProperty("chaflow.calls.diagnostics", "true"));

    public CallMediaSession(boolean video, boolean polite,
                            Consumer<String> signalSender,
                            Consumer<String> stateListener) {
        this.signalSender = Objects.requireNonNull(signalSender);
        Objects.requireNonNull(stateListener);

        rtc = WebRtc.builder()
                .eventExecutor(Platform::runLater)
                .errorHandler(error -> LOG.log(System.Logger.Level.WARNING, "media={0} runtime error={1}",
                        diagnosticId, error.getClass().getSimpleName()))
                .build();

        // Open devices before creating the peer: addTrack starts automatic SDP
        // negotiation, and camera initialization can otherwise leave an audio-only
        // offer in flight while the group peers negotiate simultaneously.
        var microphone = rtc.media().microphone();
        microphoneTrack = microphone;
        if (video) {
            var camera = rtc.media().camera();
            cameraTrack = camera;
            camera.onFrame(frame -> {
                if (localFrames.incrementAndGet() == 1) log("first local video frame");
                localPreview.accept(frame);
            });
        } else {
            cameraTrack = null;
        }

        peer = rtc.createPeer(PeerOptions.builder()
                .iceServer(System.getProperty("chaflow.webrtc.iceServer", "stun:stun.l.google.com:19302"))
                .polite(polite)
                .signaling(message -> {
                    log("SDP/ICE out=" + message.type());
                    this.signalSender.accept(message.toJson());
                })
                .build());

        peer.onError(error -> LOG.log(System.Logger.Level.WARNING, "media={0} peer error={1}",
                diagnosticId, error.getClass().getSimpleName()));

        peer.onTrack(track -> {
            log("onTrack kind=" + (track.isVideo() ? "video" : "audio"));
            if (track.isVideo()) track.asVideo().onFrame(frame -> {
                if (remoteFrames.incrementAndGet() == 1) log("first remote video frame");
                remoteVideo.accept(frame);
            });
        });
        peer.onStateChange(state -> {
            log("peer state=" + state);
            stateListener.accept(state.toString());
        });
        // Install receivers before publishing media. Advertise video first so
        // either end of a group pair can initiate an offer containing video.
        if (cameraTrack != null) {
            peer.addTrack(cameraTrack);
            log("local video track submitted");
        }
        peer.addTrack(microphoneTrack);

        if (diagnostics && video) statistics = peer.onStats(Duration.ofSeconds(5), stats -> {
            if (closed) return;
            log("video frames local=" + localFrames.get() + " remote=" + remoteFrames.get());
            // VideoStats only prints codec MIME type, dimensions, FPS and quality limitation.
            log("video out=" + stats.outboundVideo() + " in=" + stats.inboundVideo());
            for (String rtp : CallMediaDiagnostics.rtp(stats.report())) log(rtp);
            peer.withNative(connection -> connection.getIceConnectionState())
                    .thenAccept(state -> { if (!closed) log("ICE state=" + state); });
        });
    }

    public long diagnosticId() { return diagnosticId; }

    private void log(String message) {
        if (diagnostics) LOG.log(System.Logger.Level.INFO, "media={0} {1}", diagnosticId, message);
    }

    public VideoView remoteVideo() { return remoteVideo; }
    public VideoView localPreview() { return localPreview; }

    /** Enables/disables the local microphone without renegotiating the peer connection. */
    public void setMicrophoneEnabled(boolean enabled) { microphoneTrack.setEnabled(enabled); }

    /** Enables/disables the local camera; audio-only sessions have no camera track. */
    public void setCameraEnabled(boolean enabled) {
        if (cameraTrack == null) throw new IllegalStateException("Cette session ne contient pas de caméra.");
        cameraTrack.setEnabled(enabled);
    }

    public boolean isMicrophoneEnabled() {
        return !closed && !microphoneTrack.isEnded() && microphoneTrack.isEnabled();
    }

    /** Accepts only the JSON signaling messages emitted by webrtc-java. */
    public void receive(String payload) {
        if (closed || payload == null || payload.isBlank()) return;
        SignalMessage message = SignalMessage.fromJson(payload);
        log("SDP/ICE in=" + message.type());
        peer.signal(message);
    }

    /** Maps a native signaling message to the server's strict signal enum. */
    public static String signalType(String payload) {
        return switch (SignalMessage.fromJson(payload).type()) {
            case OFFER -> "OFFER";
            case ANSWER -> "ANSWER";
            case CANDIDATE, END_OF_CANDIDATES -> "ICE_CANDIDATE";
        };
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (statistics != null) statistics.close();
        log("closed; localFrames=" + localFrames.get() + " remoteFrames=" + remoteFrames.get());
        peer.close();
        rtc.close();
    }
}
