package com.chaflow.client.service;

import dev.onvoid.webrtc.client.CameraOptions;
import dev.onvoid.webrtc.client.LocalCamera;
import dev.onvoid.webrtc.client.LocalTrack;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.Subscription;
import dev.onvoid.webrtc.client.WebRtc;
import dev.onvoid.webrtc.client.javafx.VideoView;
import dev.onvoid.webrtc.media.DeviceTransport;
import dev.onvoid.webrtc.media.video.VideoDevice;
import javafx.application.Platform;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One WebRTC connection to one remote participant, plus its JavaFX video view.
 * Microphone and camera live in {@link SharedMedia}, so a group call opens each
 * device once no matter how many peers it has.
 */
public final class CallMediaSession implements AutoCloseable {
    /** Microphone, camera and local preview, shared by every peer of a call. */
    public static final class SharedMedia implements AutoCloseable {
        private final WebRtc rtc;
        private final LocalTrack microphoneTrack;
        private final LocalCamera cameraTrack;
        private final List<VideoDevice> cameraDevices;
        private final VideoView localPreview = new VideoView();
        private final AtomicLong localFrames = new AtomicLong();

        public SharedMedia(boolean video) {
            rtc = WebRtc.builder()
                    .eventExecutor(Platform::runLater)
                    .errorHandler(error -> LOG.log(System.Logger.Level.WARNING, "media runtime error={0}",
                            error.getClass().getSimpleName()))
                    .build();
            try {
                microphoneTrack = rtc.media().microphone();
                if (video) {
                    var cameras = rtc.media().devices().cameras();
                    var cameraDevice = cameras.stream()
                            .filter(device -> device.getDeviceTransport() != null
                                    && device.getDeviceTransport() != DeviceTransport.UNKNOWN)
                            .findFirst()
                            .orElse(cameras.isEmpty() ? null : cameras.get(0));
                    var camera = cameraDevice == null
                            ? rtc.media().camera()
                            : rtc.media().camera(CameraOptions.builder().device(cameraDevice).build());
                    if (cameraDevice != null) {
                        LOG.log(System.Logger.Level.INFO, "selected camera index={0}/{1} name={2} transport={3}",
                                cameras.indexOf(cameraDevice) + 1, cameras.size(), cameraDevice.getName(),
                                cameraDevice.getDeviceTransport());
                    }
                    cameraTrack = camera;
                    cameraDevices = List.copyOf(cameras);
                    camera.onFrame(frame -> {
                        if (localFrames.incrementAndGet() == 1) LOG.log(System.Logger.Level.INFO, "first local video frame");
                        localPreview.accept(frame);
                    });
                } else {
                    cameraTrack = null;
                    cameraDevices = List.of();
                }
            } catch (RuntimeException | Error error) {
                rtc.close();
                throw error;
            }
        }

        @Override public void close() { rtc.close(); }

        public List<VideoDevice> cameraDevices() { return cameraDevices; }
        public VideoDevice cameraDevice() { return cameraTrack == null ? null : cameraTrack.device(); }

        public CompletableFuture<Void> switchCamera(VideoDevice device) {
            if (cameraTrack == null) throw new IllegalStateException("Cette session ne contient pas de caméra.");
            int index = cameraDevices.indexOf(Objects.requireNonNull(device));
            if (index < 0) throw new IllegalArgumentException("Cette caméra n’est pas disponible.");
            return cameraTrack.switchCamera(device).thenRun(() ->
                    LOG.log(System.Logger.Level.INFO, "selected camera index={0}/{1} name={2} transport={3}",
                            index + 1, cameraDevices.size(), device.getName(), device.getDeviceTransport()));
        }
    }

    /** TURN relay announced by the ChaFlow server; {@code urls} may be comma-separated. */
    public record TurnServer(String urls, String username, String password) {
        /** Returns null when the server has no complete TURN configuration. */
        public static TurnServer from(Map<String, Object> config) {
            if (config == null || !(config.get("turnUrls") instanceof String urls) || urls.isBlank()
                    || !(config.get("username") instanceof String username) || username.isBlank()
                    || !(config.get("password") instanceof String password) || password.isBlank()) return null;
            return new TurnServer(urls, username, password);
        }

        @Override public String toString() { return "TurnServer[urls=" + urls + "]"; }
    }

    private final SharedMedia media;
    private final boolean ownsMedia;
    private final Peer peer;
    private final VideoView remoteVideo = new VideoView();
    private final Consumer<String> signalSender;
    private volatile boolean closed;
    private Subscription statistics;
    private static final System.Logger LOG = System.getLogger("com.chaflow.calls.media");
    private static final AtomicLong SESSIONS = new AtomicLong();
    private final long diagnosticId = SESSIONS.incrementAndGet();
    private final AtomicLong remoteFrames = new AtomicLong();
    private final boolean diagnostics = Boolean.parseBoolean(System.getProperty("chaflow.calls.diagnostics", "true"));

    /** Private call: this session opens the devices and releases them when closed. */
    public CallMediaSession(boolean video, boolean polite, TurnServer turn,
                            Consumer<String> signalSender,
                            Consumer<String> stateListener) {
        this(new SharedMedia(video), true, polite, turn, signalSender, stateListener);
    }

    /** Group call: the caller owns {@code media} and closes it when the call ends. */
    public CallMediaSession(SharedMedia media, boolean polite, TurnServer turn,
                            Consumer<String> signalSender,
                            Consumer<String> stateListener) {
        this(media, false, polite, turn, signalSender, stateListener);
    }

    private CallMediaSession(SharedMedia media, boolean ownsMedia, boolean polite, TurnServer turn,
                             Consumer<String> signalSender, Consumer<String> stateListener) {
        this.media = Objects.requireNonNull(media);
        this.ownsMedia = ownsMedia;
        try {
            this.signalSender = Objects.requireNonNull(signalSender);
            Objects.requireNonNull(stateListener);
            peer = createPeer(polite, turn);
            publish(stateListener);
        } catch (RuntimeException | Error error) {
            if (ownsMedia) media.close();
            throw error;
        }
    }

    private Peer createPeer(boolean polite, TurnServer turn) {
        var options = PeerOptions.builder()
                .iceServer(System.getProperty("chaflow.webrtc.iceServer", "stun:stun.l.google.com:19302"))
                .polite(polite)
                .signaling(message -> {
                    log("SDP/ICE out=" + message.type());
                    this.signalSender.accept(message.toJson());
                });
        if (turn != null) {
            for (String url : turn.urls().split(",")) {
                if (!url.isBlank()) options.iceServer(url.trim(), turn.username(), turn.password());
            }
        }
        log("TURN relay configured=" + (turn != null));
        return media.rtc.createPeer(options.build());
    }

    private void publish(Consumer<String> stateListener) {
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
        boolean video = media.cameraTrack != null;
        if (video) {
            peer.addTrack(media.cameraTrack);
            log("local video track submitted");
        }
        peer.addTrack(media.microphoneTrack);

        if (diagnostics && video) statistics = peer.onStats(Duration.ofSeconds(5), stats -> {
            if (closed) return;
            log("video frames local=" + media.localFrames.get() + " remote=" + remoteFrames.get());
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
    public VideoView localPreview() { return media.localPreview; }
    public List<VideoDevice> cameraDevices() { return media.cameraDevices(); }
    public VideoDevice cameraDevice() { return media.cameraDevice(); }
    public CompletableFuture<Void> switchCamera(VideoDevice device) { return media.switchCamera(device); }

    /** Enables/disables the local microphone without renegotiating the peer connection. */
    public void setMicrophoneEnabled(boolean enabled) { media.microphoneTrack.setEnabled(enabled); }

    /** Enables/disables the local camera; audio-only sessions have no camera track. */
    public void setCameraEnabled(boolean enabled) {
        if (media.cameraTrack == null) throw new IllegalStateException("Cette session ne contient pas de caméra.");
        media.cameraTrack.setEnabled(enabled);
    }

    public boolean isMicrophoneEnabled() {
        return !closed && !media.microphoneTrack.isEnded() && media.microphoneTrack.isEnabled();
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
        log("closed; localFrames=" + media.localFrames.get() + " remoteFrames=" + remoteFrames.get());
        peer.close();
        if (ownsMedia) media.close();
    }
}
