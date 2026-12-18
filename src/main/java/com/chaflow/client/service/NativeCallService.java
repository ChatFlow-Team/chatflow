package com.chaflow.client.service;

import com.chaflow.client.controller.ChatController;
import com.chaflow.client.view.NativeCallWindow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import javafx.application.Platform;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Owns the native WebRTC runtime for one active ChatFlow call. */
public final class NativeCallService implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STUN = System.getProperty("chaflow.stun", "stun:stun.l.google.com:19302");
    private static final String TURN_URL = System.getProperty("chaflow.turn.url", "");
    private static final String TURN_USER = System.getProperty("chaflow.turn.username", "");
    private static final String TURN_PASSWORD = System.getProperty("chaflow.turn.password", "");

    private final String token;
    private final ChatController chat;
    private final ExecutorService io;
    private final ExecutorService signalingIo = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "chatflow-webrtc-signaling");
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<String> status;
    private final Object lock = new Object();
    private final List<String> pendingSignals = new ArrayList<>();
    private final Map<Long, List<String>> earlySignals = new HashMap<>();
    private volatile long callId = -1;
    private volatile String callType;
    private volatile boolean initiator;
    private volatile boolean closed;
    private WebRtc runtime;
    private Peer peer;
    private NativeCallWindow window;

    public NativeCallService(String token, ChatController chat, ExecutorService io, Consumer<String> status) {
        this.token = Objects.requireNonNull(token);
        this.chat = Objects.requireNonNull(chat);
        this.io = Objects.requireNonNull(io);
        this.status = Objects.requireNonNull(status);
    }

    /** Must be called on the JavaFX application thread. */
    public void start(long id, String type, boolean caller, NativeCallWindow callWindow) {
        closeCurrent(false);
        callId = id;
        synchronized (lock) {
            pendingSignals.addAll(earlySignals.getOrDefault(id, List.of()));
            earlySignals.remove(id);
        }
        callType = type == null ? "AUDIO" : type.toUpperCase();
        initiator = caller;
        window = Objects.requireNonNull(callWindow);
        closed = false;
        window.show();
        window.setStatus("Initialisation du microphone et de la connexion WebRTC…");
        io.submit(this::createPeer);
    }

    private void createPeer() {
        try {
            WebRtc rtc = WebRtc.builder().eventExecutor(Platform::runLater)
                    .errorHandler(error -> report("Erreur WebRTC : " + useful(error)))
                    .build();
            var options = PeerOptions.builder()
                    .name("chatflow-call-" + callId)
                    .iceServer(STUN)
                    .polite(!initiator)
                    .signaling(this::sendSignal);
            if (!TURN_URL.isBlank() && !TURN_USER.isBlank()) {
                options.iceServer(TURN_URL, TURN_USER, TURN_PASSWORD);
            }
            Peer created = rtc.createPeer(options.build());
            created.addTrack(rtc.media().microphone());
            if ("VIDEO".equals(callType)) {
                var camera = rtc.media().camera();
                created.addTrack(camera);
                NativeCallWindow current = window;
                if (current != null) camera.onFrame(current.localVideo());
            }
            created.onTrack(track -> {
                if (track.isVideo() && window != null) track.asVideo().onFrame(window.remoteVideo());
            });
            created.onStateChange(state -> {
                String message = switch (state.name()) {
                    case "CONNECTED" -> "Appel connecté";
                    case "CONNECTING" -> "Connexion audio/vidéo en cours…";
                    case "DISCONNECTED" -> "Connexion interrompue, tentative de rétablissement…";
                    case "FAILED" -> "Connexion WebRTC échouée. Vérifiez STUN/TURN et le réseau.";
                    case "CLOSED" -> "Appel terminé";
                    default -> "Initialisation WebRTC…";
                };
                report(message);
            });
            created.onError(error -> report("Erreur de négociation WebRTC : " + useful(error)));
            synchronized (lock) {
                if (closed) { created.close(); rtc.close(); return; }
                runtime = rtc;
                peer = created;
                for (String signal : pendingSignals) created.signal(SignalMessage.fromJson(signal));
                pendingSignals.clear();
            }
        } catch (Throwable error) {
            long failedCallId = callId;
            report("Impossible de démarrer l'appel natif : " + useful(error));
            closeCurrent(true);
            if (failedCallId > 0) {
                io.submit(() -> {
                    try { chat.endCall(token, failedCallId); }
                    catch (Exception ignored) { }
                });
            }
        }
    }

    private void sendSignal(SignalMessage message) {
        if (closed || callId <= 0) return;
        String payload = message.toJson();
        String type;
        try {
            JsonNode node = JSON.readTree(payload);
            JsonNode descriptionNode = node.has("description") ? node.path("description") : node;
            if (descriptionNode.hasNonNull("type")) {
                String description = descriptionNode.path("type").asText();
                type = "offer".equalsIgnoreCase(description) ? "OFFER" : "ANSWER";
            } else {
                type = "ICE_CANDIDATE";
            }
            long activeId = callId;
            signalingIo.submit(() -> {
                if (closed || activeId != callId) return;
                try {
                    chat.sendCallSignal(token, activeId, type, payload);
                } catch (Exception error) {
                    report("Échec de l'envoi du signal WebRTC : " + useful(error));
                }
            });
        } catch (Exception error) {
            report("Échec de l'envoi du signal WebRTC : " + useful(error));
        }
    }

    public void receiveSignal(long incomingCallId, String payload) {
        if (payload == null || payload.isBlank()) return;
        try {
            SignalMessage signal = SignalMessage.fromJson(payload);
            synchronized (lock) {
                if (incomingCallId != callId || closed) {
                    earlySignals.computeIfAbsent(incomingCallId, ignored -> new ArrayList<>()).add(payload);
                } else if (peer == null) pendingSignals.add(payload);
                else peer.signal(signal);
            }
        } catch (Exception error) {
            report("Signal WebRTC invalide : " + useful(error));
        }
    }

    public void finish(String message) {
        if (callId <= 0) return;
        closeCurrent(true);
        if (message != null && !message.isBlank()) report(message);
    }

    private void report(String message) {
        Platform.runLater(() -> {
            NativeCallWindow current = window;
            if (current != null) current.setStatus(message);
            status.accept(message);
        });
    }

    private void closeCurrent(boolean closeWindow) {
        WebRtc oldRuntime;
        Peer oldPeer;
        NativeCallWindow oldWindow;
        synchronized (lock) {
            closed = true;
            oldRuntime = runtime;
            oldPeer = peer;
            oldWindow = window;
            runtime = null;
            peer = null;
            window = null;
            pendingSignals.clear();
            if (closeWindow) earlySignals.clear();
            callId = -1;
        }
        try { if (oldPeer != null) oldPeer.close(); } catch (Exception ignored) { }
        try { if (oldRuntime != null) oldRuntime.close(); } catch (Exception ignored) { }
        if (closeWindow && oldWindow != null) Platform.runLater(oldWindow::close);
    }

    @Override public void close() {
        closeCurrent(true);
        signalingIo.shutdownNow();
    }

    private static String useful(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }
}
