package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.service.CallMediaSession;
import com.chaflow.client.service.CallSignalBuffer;
import com.chaflow.client.service.CallSignalSender;
import com.chaflow.client.service.MediaPermissionService;
import dev.onvoid.webrtc.media.video.VideoDevice;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import static com.chaflow.client.view.MessengerView.errorMessage;
import static com.chaflow.client.view.MessengerView.number;
import static com.chaflow.client.view.MessengerView.parseLong;
import static com.chaflow.client.view.MessengerView.text;

final class MessengerCallCoordinator {
    private final MessengerView view;
    private final SocketClient.AuthResult account;
    private final ChatController chat;
    private final ExecutorService io;
    private final LocalWebView page;
    private final MessengerAttachmentCoordinator attachments;
    private long activeCallId = -1;
    private boolean pendingIncomingVideo;
    private long incomingCallId = -1;
    private boolean callActionPending;
    private boolean mediaStarting;
    private long callRevision;
    private String callPeerName = "Votre interlocuteur";
    private CallMediaSession mediaSession;
    private Stage callStage;
    private Label callStateLabel;
    private Label callDurationLabel;
    private Button callCameraButton;
    private Timeline callTimer;
    private long activeGroupCallId = -1;
    private long activeGroupCallConversationId = -1;
    private long activeGroupCallCreatorId = -1;
    private String activeGroupCallType = "AUDIO";
    private Stage groupCallStage;
    private Label groupCallStateLabel;
    private Label groupCallParticipantsLabel;
    private final Set<Long> groupParticipants = new LinkedHashSet<>();
    private final Map<Long, String> groupParticipantNames = new java.util.LinkedHashMap<>();
    private final Map<Long, String> groupMediaStates = new java.util.LinkedHashMap<>();
    private final Map<Long, CallMediaSession> groupMediaSessions = new ConcurrentHashMap<>();
    private final Map<Long, List<String>> pendingGroupSignals = new ConcurrentHashMap<>();
    private final Map<Long, CallSignalSender> groupSignalSenders = new ConcurrentHashMap<>();
    private final Set<Long> groupPeersStarting = ConcurrentHashMap.newKeySet();
    private FlowPane groupVideoGrid;
    private CompletableFuture<CallMediaSession.SharedMedia> groupDevices;
    private boolean groupVideoEnabled;
    private Button hangupButton;
    private Button groupMuteButton;
    private Button groupCameraButton;
    private boolean groupMicrophoneEnabled = true;
    private boolean groupCameraActive = true;
    private final CallSignalBuffer pendingCallSignals = new CallSignalBuffer();
    private final CallSignalSender callSignalSender;
    private static final System.Logger CALL_LOG = System.getLogger("com.chaflow.calls");

    MessengerCallCoordinator(MessengerView view) {
        this.view = view;
        account = view.account();
        chat = view.chat();
        io = view.executor();
        page = view.page();
        attachments = view.attachments();
        callSignalSender = new CallSignalSender(id -> !view.isClosed() && activeCallId == id,
                (id, type, payload) -> chat.signalCall(account.token(), id, type, payload),
                (id, error) -> onUi(() -> {
                    if (activeCallId == id) status("Signalisation d’appel : " + errorMessage(error));
                }));
    }

    private void onUi(Runnable action) { view.onUi(action); }
    private void status(String message) { view.status(message); }
    private void run(MessengerView.Request request) { view.run(request); }
    private void refreshHistory() { view.refreshHistory(); }

    private static String throwableMessage(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error instanceof Exception exception ? errorMessage(exception) : error.getClass().getSimpleName();
    }

    boolean handleServerEvent(String type, Map<String, Object> event) {
        switch (type) {
            case "CALL_INCOMING" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> incomingCall(data));
            }
            case "CALL_ACCEPTED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> callAccepted(data));
            }
            case "CALL_REJECTED", "CALL_ENDED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> {
                    long id = number(data, "callId");
                    if (id == activeCallId || id == incomingCallId) {
                        finishCall("CALL_REJECTED".equals(type) ? "Appel refusé." : "L’appel est terminé.");
                    }
                    refreshHistory();
                });
            }
            case "CALL_SIGNAL" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> receiveCallSignal(data));
            }
            case "GROUP_CALL_INVITED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> incomingGroupCall(data));
            }
            case "GROUP_CALL_PARTICIPANT_JOINED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> {
                    Map<?, ?> call = groupCallData(data);
                    if (number(call, "callId") != activeGroupCallId || groupCallStage == null) return;
                    long joinedId = number(data, "userId");
                    if (joinedId <= 0) return;
                    groupParticipants.add(joinedId);
                    updateGroupCallParticipants();
                    if (!groupParticipantNames.containsKey(joinedId)) loadGroupParticipantNames();
                    updateGroupCallState("Un participant a rejoint l’appel.");
                    page.call("showStatus", "Un participant a rejoint l’appel de groupe.", "info");
                    if (joinedId != account.userId()) startGroupPeer(joinedId);
                });
            }
            case "GROUP_CALL_PARTICIPANT_LEFT" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> {
                    if (number(groupCallData(data), "callId") != activeGroupCallId) return;
                    long leftId = number(data, "userId");
                    groupParticipants.remove(leftId);
                    groupMediaStates.remove(leftId);
                    closeGroupPeer(leftId);
                    updateGroupCallParticipants();
                    updateGroupCallState("Un participant a quitté l’appel.");
                    page.call("showStatus", "Un participant a quitté l’appel de groupe.", "info");
                });
            }
            case "GROUP_CALL_ENDED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> {
                    if (number(groupCallData(data), "callId") == activeGroupCallId) {
                        finishGroupCall("L’appel de groupe est terminé.");
                    }
                });
            }
            case "GROUP_CALL_SIGNAL" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> receiveGroupSignal(data));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    boolean hasActiveGroupCall() {
        return activeGroupCallId > 0;
    }

    boolean microphoneReserved() {
        return activeCallId > 0 || activeGroupCallId > 0 || incomingCallId > 0
                || callActionPending || mediaStarting;
    }

    boolean callActionOrCallActive() {
        return activeCallId > 0 || activeGroupCallId > 0 || incomingCallId > 0 || callActionPending;
    }

    void closeSignaling() {
        pendingCallSignals.clear();
        callSignalSender.close();
    }

    CallMediaSession detachMedia() {
        CallMediaSession closingMedia = mediaSession;
        mediaSession = null;
        if (callStage != null) {
            callStage.setOnCloseRequest(null);
            callStage.close();
            callStage = null;
        }
        return closingMedia;
    }

        public void startCall(String type) {
            if (view.isClosed() || callActionPending || activeCallId > 0 || incomingCallId > 0) return;
            callActionPending = true;
            long revision = callRevision;
            Map<String, Object> conversation = view.conversations.stream()
                    .filter(row -> number(row, "id") == view.selectedId).findFirst().orElse(null);
            boolean video = "VIDEO".equalsIgnoreCase(type);
            if (!MediaPermissionService.request(page.root().getScene() == null ? null
                    : page.root().getScene().getWindow(), video, account.userId())) {
                callActionPending = false;
                status(video ? "Autorisation de la caméra et du microphone refusée. Appel annulé."
                        : "Autorisation du microphone refusée. Appel annulé.");
                return;
            }
            if (view.isClosed() || revision != callRevision) return;
            if (conversation == null || number(conversation, "otherId") <= 0) {
                callActionPending = false;
                status("Ouvrez une conversation privée avant de lancer un appel.");
                return;
            }
            long recipient = number(conversation, "otherId");
            callPeerName = text(conversation, "displayName");
            pendingCallSignals.beginOutgoing();
            callRequest(() -> {
                Map<String, Object> result = chat.startCall(account.token(), recipient, type);
                long callId = number(result, "callId");
                onUi(() -> {
                    if (revision != callRevision) return;
                    callActionPending = false;
                    activeCallId = callId;
                    boolean acceptedEarly = pendingCallSignals.activate(callId);
                    openCallWindow(video, "Appel sortant · En attente de réponse…");
                    if (acceptedEarly) {
                        callStateLabel.setText("Connexion à l’appel…");
                        startMedia(callId, video, false);
                    } else status("Appel lancé. En attente de réponse…");
                });
            });
        }

        public void acceptCall(String callId) {
            if (view.isClosed() || callActionPending || !Long.toString(incomingCallId).equals(callId)) return;
            long id = incomingCallId;
            callActionPending = true;
            boolean video = pendingIncomingVideo;
            boolean allowed = MediaPermissionService.request(
                    page.root().getScene().getWindow(), video, account.userId());
            // A terminal socket event can arrive during the modal dialog's nested event loop.
            if (view.isClosed() || incomingCallId != id) return;
            if (!allowed) {
                callRequest(() -> {
                    chat.rejectCall(account.token(), id);
                    onUi(() -> {
                        if (incomingCallId == id) finishCall("Autorisation refusée. Appel rejeté.");
                        refreshHistory();
                    });
                });
                return;
            }
            callRequest(() -> {
                Map<String, Object> result = chat.acceptCall(account.token(), id);
                onUi(() -> {
                    if (incomingCallId != id) return;
                    callActionPending = false;
                    incomingCallId = -1;
                    page.call("closeIncomingCall");
                    activeCallId = number(result, "callId");
                    pendingCallSignals.activate(activeCallId);
                    openCallWindow(video, "Connexion à l’appel…");
                    startMedia(activeCallId, video, true);
                });
            });
        }

        public void rejectCall(String callId) {
            if (view.isClosed() || callActionPending || !Long.toString(incomingCallId).equals(callId)) return;
            long id = incomingCallId;
            callActionPending = true;
            callRequest(() -> {
                chat.rejectCall(account.token(), id);
                onUi(() -> {
                    if (incomingCallId == id) finishCall("Appel refusé.");
                    refreshHistory();
                });
            });
        }

        public void endCall() {
            long id = activeCallId;
            if (id <= 0) { finishCall("Appel terminé."); return; }
            run(() -> chat.endCall(account.token(), id));
            finishCall("Appel terminé.");
        }

        public void startGroupCall(String type) {
            if (view.isClosed() || callActionPending || activeCallId > 0 || incomingCallId > 0
                    || activeGroupCallId > 0 || view.selectedId <= 0) return;
            Map<String,Object> conversation = view.conversations.stream()
                    .filter(row -> number(row, "id") == view.selectedId).findFirst().orElse(null);
            if (conversation == null || !"GROUPE".equalsIgnoreCase(text(conversation, "nature"))) {
                status("Sélectionnez une conversation de groupe."); return;
            }
            boolean video = "VIDEO".equalsIgnoreCase(type);
            if (page.root().getScene() == null || !MediaPermissionService.request(
                    page.root().getScene().getWindow(), video, account.userId())) {
                status(video ? "Autorisation de la caméra et du microphone refusée. Appel annulé."
                        : "Autorisation du microphone refusée. Appel annulé.");
                return;
            }
            callActionPending = true;
            long conversationId = view.selectedId;
            run(() -> {
                try {
                    Map<String,Object> result = chat.startGroupCall(account.token(), conversationId, type);
                    onUi(() -> {
                        callActionPending = false;
                        activeGroupCallId = number(result, "callId");
                        activeGroupCallConversationId = conversationId;
                        activeGroupCallCreatorId = number(result, "createdBy");
                        activeGroupCallType = type;
                        openGroupCallWindow("Appel de groupe créé. En attente des participants…");
                        startGroupMedia(result);
                    });
                } catch (Exception error) {
                    onUi(() -> { callActionPending = false; status("Impossible de démarrer l’appel de groupe : " + errorMessage(error)); });
                }
            });
        }

        public void acceptGroupCall(String callId) {
            if (view.isClosed() || callActionPending || activeCallId > 0) return;
            long id; try { id = Long.parseLong(callId); } catch (Exception e) { return; }
            boolean video = "VIDEO".equalsIgnoreCase(activeGroupCallType);
            if (page.root().getScene() == null || !MediaPermissionService.request(
                    page.root().getScene().getWindow(), video, account.userId())) {
                declineGroupCall(callId);
                activeGroupCallId = -1;
                status(video ? "Autorisation caméra/micro refusée. Invitation refusée."
                        : "Autorisation du microphone refusée. Invitation refusée.");
                return;
            }
            callActionPending = true;
            run(() -> {
                try {
                    Map<String,Object> result = chat.joinGroupCall(account.token(), id);
                    onUi(() -> {
                        callActionPending = false; activeGroupCallId = id;
                        activeGroupCallConversationId = number(result, "conversationId");
                        activeGroupCallCreatorId = number(result, "createdBy");
                        activeGroupCallType = text(result, "type");
                        openGroupCallWindow("Vous avez rejoint la salle de groupe.");
                        startGroupMedia(result);
                    });
                } catch (Exception error) { onUi(() -> { callActionPending = false; status("Impossible de rejoindre : " + errorMessage(error)); }); }
            });
        }

        public void declineGroupCall(String callId) {
            try { long id = Long.parseLong(callId); run(() -> { try { chat.declineGroupCall(account.token(), id); }
                catch (Exception error) { onUi(() -> status(errorMessage(error))); } }); } catch (Exception ignored) { }
        }

        public void leaveGroupCall() {
            long id = activeGroupCallId; if (id <= 0) return;
            run(() -> { try { chat.leaveGroupCall(account.token(), id); } catch (Exception error) { onUi(() -> status(errorMessage(error))); } });
            finishGroupCall("Vous avez quitté l’appel de groupe.");
        }

        public void endGroupCall() {
            long id = activeGroupCallId; if (id <= 0) return;
            run(() -> { try { chat.endGroupCall(account.token(), id); } catch (Exception error) { onUi(() -> status(errorMessage(error))); } });
            finishGroupCall("Appel de groupe terminé pour tous.");
        }

    void incomingGroupCall(Map<?, ?> data) {
        long id = number(data, "callId");
        if (activeGroupCallId > 0 || activeCallId > 0 || callActionPending) return;
        activeGroupCallId = id;
        activeGroupCallConversationId = number(data, "conversationId");
        activeGroupCallCreatorId = number(data, "createdBy");
        activeGroupCallType = text(data, "type");
        String groupName = view.conversations.stream()
                .filter(row -> number(row, "id") == activeGroupCallConversationId)
                .map(row -> text(row, "displayName")).findFirst().orElse("Groupe ChatFlow");
        page.call("groupCallNotification", activeGroupCallType, groupName);
        Alert invitation = new Alert(Alert.AlertType.CONFIRMATION);
        invitation.setTitle("Invitation à un appel de groupe");
        invitation.setHeaderText("Appel " + ("VIDEO".equalsIgnoreCase(activeGroupCallType) ? "vidéo" : "audio") + " de groupe");
        invitation.setContentText("Une conversation de groupe vous invite à rejoindre un appel (maximum 10 participants).\n\nVous pouvez rejoindre avec votre microphone (et votre caméra pour un appel vidéo).");
        ButtonType join = new ButtonType("Rejoindre");
        ButtonType decline = new ButtonType("Refuser");
        invitation.getButtonTypes().setAll(join, decline);
        if (page.root().getScene() != null) invitation.initOwner(page.root().getScene().getWindow());
        ButtonType answer = invitation.showAndWait().orElse(decline);
        if (activeGroupCallId != id || view.isClosed()) return;
        if (answer == join) this.acceptGroupCall(Long.toString(id));
        else { this.declineGroupCall(Long.toString(id)); activeGroupCallId = -1; pendingGroupSignals.clear(); }
    }

    void openGroupCallWindow(String message) {
        groupVideoEnabled = "VIDEO".equalsIgnoreCase(activeGroupCallType);
        if (groupCallStage != null) { updateGroupCallState(message); groupCallStage.toFront(); return; }
        groupCallStateLabel = new Label(message);
        groupCallStateLabel.setWrapText(true);
        Label title = new Label("Appel " + ("VIDEO".equalsIgnoreCase(activeGroupCallType) ? "vidéo" : "audio") + " de groupe");
        title.setStyle("-fx-font-size: 23px; -fx-font-weight: 800; -fx-text-fill: #191b32;");
        groupCallParticipantsLabel = new Label("Présence dans l’appel…");
        groupCallParticipantsLabel.setStyle("-fx-background-color: #eee9ff; -fx-text-fill: #6042ce; -fx-font-size: 13px; -fx-font-weight: bold; -fx-padding: 10 16; -fx-background-radius: 18;");
        Label conversation = new Label(view.conversations.stream().filter(row -> number(row, "id") == activeGroupCallConversationId)
                .map(row -> text(row, "displayName")).findFirst().orElse("Appel de groupe"));
        conversation.setStyle("-fx-text-fill: #65627a; -fx-font-size: 12px;");
        groupVideoGrid = new FlowPane(12, 12);
        groupVideoGrid.setPrefWrapLength(650);
        groupVideoGrid.setAlignment(Pos.CENTER);
        groupVideoGrid.setStyle("-fx-background-color: #f5f3fb; -fx-background-radius: 18; -fx-padding: 18;");
        groupMicrophoneEnabled = true;
        groupCameraActive = groupVideoEnabled;
        groupMuteButton = new Button("🎙 Micro activé");
        groupMuteButton.setOnAction(e -> toggleGroupMicrophone());
        groupCameraButton = new Button(groupVideoEnabled ? "▣ Caméra activée" : "Caméra indisponible");
        groupCameraButton.setDisable(!groupVideoEnabled);
        groupCameraButton.setOnAction(e -> toggleGroupCamera());
        Button chooseCamera = new Button("Choisir caméra");
        chooseCamera.setDisable(!groupVideoEnabled);
        chooseCamera.setOnAction(e -> chooseGroupCamera());
        Button leave = new Button("Quitter l’appel");
        leave.setOnAction(e -> this.leaveGroupCall());
        Button end = new Button("Terminer pour tous");
        end.setOnAction(e -> this.endGroupCall());
        end.setDisable(activeGroupCallCreatorId != account.userId());
        groupMuteButton.setStyle("-fx-background-color: #eee9ff; -fx-text-fill: #6042ce; -fx-font-weight: bold; -fx-background-radius: 12; -fx-padding: 11 16;");
        groupCameraButton.setStyle("-fx-background-color: #eee9ff; -fx-text-fill: #6042ce; -fx-font-weight: bold; -fx-background-radius: 12; -fx-padding: 11 16;");
        chooseCamera.setStyle("-fx-background-color: #eee9ff; -fx-text-fill: #6042ce; -fx-font-weight: bold; -fx-background-radius: 12; -fx-padding: 11 16;");
        leave.setStyle("-fx-background-color: #fff0ef; -fx-text-fill: #b42318; -fx-font-weight: bold; -fx-background-radius: 12; -fx-padding: 11 16;");
        end.setStyle("-fx-background-color: #b42318; -fx-text-fill: white; -fx-font-weight: bold; -fx-background-radius: 12; -fx-padding: 11 16;");
        HBox controls = new HBox(10, groupMuteButton, groupCameraButton, chooseCamera, leave, end); controls.setAlignment(Pos.CENTER);
        javafx.scene.control.ScrollPane participants = new javafx.scene.control.ScrollPane(groupVideoGrid);
        participants.setFitToWidth(true);
        participants.setMinHeight(180);
        participants.setStyle("-fx-background-color: transparent; -fx-background: #f5f3fb;");
        groupVideoGrid.prefWrapLengthProperty().bind(participants.widthProperty().subtract(32));
        VBox.setVgrow(participants, javafx.scene.layout.Priority.ALWAYS);
        VBox content = new VBox(16, title, conversation, groupCallParticipantsLabel,
                groupCallStateLabel, participants, controls);
        content.getStyleClass().add("group-call");
        content.setAlignment(Pos.CENTER); content.setPadding(new Insets(30));
        content.setStyle("-fx-background-color: linear-gradient(to bottom right, #ffffff, #f5f2ff);");
        groupCallStage = new Stage();
        if (page.root().getScene() != null) groupCallStage.initOwner(page.root().getScene().getWindow());
        groupCallStage.setTitle("ChatFlow · Appel de groupe");
        Scene scene = new Scene(content, 860, 680);
        scene.getStylesheets().add(getClass().getResource("/com/chaflow/client/calls.css").toExternalForm());
        groupCallStage.setScene(scene);
        groupCallStage.setMinWidth(740);
        groupCallStage.setMinHeight(520);
        groupCallStage.setOnCloseRequest(e -> { e.consume(); this.leaveGroupCall(); });
        groupCallStage.show();
    }

    /** Build a small WebRTC mesh: one authenticated peer connection per remote participant. */
    void startGroupMedia(Map<String, Object> call) {
        groupVideoEnabled = "VIDEO".equalsIgnoreCase(activeGroupCallType);
        groupParticipants.add(account.userId());
        loadGroupParticipantNames();
        Object participants = call.get("participants");
        if (participants instanceof List<?> ids) {
            for (Object value : ids) {
                long participantId = value instanceof Number n ? n.longValue() : parseLong(value);
                if (participantId > 0) groupParticipants.add(participantId);
                if (participantId > 0 && participantId != account.userId()) startGroupPeer(participantId);
            }
        }
        updateGroupCallParticipants();
        updateGroupMicrophoneButton();
        updateGroupCallState("Connexion en cours");
    }

    void startGroupPeer(long remoteUserId) {
        attachments.cancelVoiceRecording();
        long callId = activeGroupCallId;
        if (callId <= 0 || remoteUserId <= 0 || remoteUserId == account.userId()
                || groupMediaSessions.containsKey(remoteUserId) || !groupPeersStarting.add(remoteUserId)) return;
        groupMediaStates.put(remoteUserId, "Connexion en cours");
        updateGroupCallParticipants();
        boolean video = groupVideoEnabled;
        CallSignalSender sender = new CallSignalSender(id -> !view.isClosed() && activeGroupCallId == id,
                (id, type, payload) -> chat.signalGroupCall(account.token(), id, remoteUserId, type, payload),
                (id, error) -> onUi(() -> {
                    if (activeGroupCallId == id) updateGroupCallState("Échec de connexion : " + errorMessage(error));
                }));
        groupSignalSenders.put(remoteUserId, sender);
        CompletableFuture<CallMediaSession.SharedMedia> devices = groupDevices(video);
        io.submit(() -> {
            CallMediaSession created;
            try {
                // Stable tie-breaker prevents both ends of a mesh pair from being impolite.
                boolean polite = account.userId() > remoteUserId;
                created = new CallMediaSession(devices.join(), polite, turnServer(callId, true), payload -> sender.send(callId, payload), state -> onUi(() -> {
                    if (activeGroupCallId == callId && groupSignalSenders.get(remoteUserId) == sender) {
                        groupMediaStates.put(remoteUserId, groupMediaLabel(state));
                        updateGroupCallParticipants();
                    }
                }));
            } catch (Exception error) {
                if (groupSignalSenders.remove(remoteUserId, sender)) groupPeersStarting.remove(remoteUserId);
                sender.close();
                onUi(() -> {
                    // Let the next peer retry if the devices could not be opened.
                    if (groupDevices == devices && devices.isCompletedExceptionally()) groupDevices = null;
                    if (activeGroupCallId == callId && groupParticipants.contains(remoteUserId)) {
                        groupMediaStates.put(remoteUserId, "Échec de connexion");
                        updateGroupCallParticipants();
                        updateGroupCallState("Microphone/caméra indisponible : " + errorMessage(
                                error.getCause() instanceof Exception cause ? cause : error));
                    }
                });
                return;
            }
            Platform.runLater(() -> {
                if (view.isClosed() || activeGroupCallId != callId || groupSignalSenders.get(remoteUserId) != sender
                        || !groupPeersStarting.remove(remoteUserId)) {
                    sender.close();
                    io.submit(created::close);
                    return;
                }
                try {
                    created.setMicrophoneEnabled(groupMicrophoneEnabled);
                    if (video) created.setCameraEnabled(groupCameraActive);
                    groupMediaSessions.put(remoteUserId, created);
                    List<String> waiting = pendingGroupSignals.remove(remoteUserId);
                    if (waiting != null) waiting.forEach(created::receive);
                    updateGroupMicrophoneButton();
                } catch (RuntimeException error) {
                    closeGroupPeer(remoteUserId);
                    io.submit(created::close);
                    updateGroupCallState("Échec de connexion : " + errorMessage(error));
                    return;
                }
                updateGroupCallParticipants();
            });
        });
    }

    CompletableFuture<CallMediaSession.SharedMedia> groupDevices(boolean video) {
        if (groupDevices == null) {
            // Queued on the same single-thread executor, ahead of the peers that need it.
            groupDevices = CompletableFuture.supplyAsync(() -> {
                try { attachments.voiceCapture().released().get(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (Exception error) { throw new IllegalStateException("Le microphone est encore occupé.", error); }
                return new CallMediaSession.SharedMedia(video);
            }, io);
        }
        return groupDevices;
    }

    /** Asks the server for its TURN relay; calls still work on a LAN without one. */
    CallMediaSession.TurnServer turnServer(long callId, boolean groupCall) {
        try {
            return CallMediaSession.TurnServer.from(chat.iceConfig(account.token(), callId, groupCall));
        } catch (Exception error) {
            CALL_LOG.log(System.Logger.Level.WARNING, "No ICE configuration from server: {0}",
                    error.getClass().getSimpleName());
            return null;
        }
    }

    void receiveGroupSignal(Map<?, ?> data) {
        long callId = number(data, "callId");
        long fromUserId = number(data, "fromUserId");
        String payload = text(data, "payload");
        if (callId != activeGroupCallId || fromUserId <= 0 || payload.isBlank()) return;
        CallMediaSession session = groupMediaSessions.get(fromUserId);
        if (session != null) {
            try { session.receive(payload); }
            catch (Exception error) { updateGroupCallState("Échec de connexion."); }
        } else {
            List<String> queue = pendingGroupSignals.computeIfAbsent(fromUserId, ignored -> new ArrayList<>());
            synchronized (queue) { if (queue.size() < 128) queue.add(payload); }
            if (groupCallStage != null && groupParticipants.contains(fromUserId)) startGroupPeer(fromUserId);
        }
    }

    void closeGroupPeer(long userId) {
        if (userId <= 0) return;
        CallSignalSender sender = groupSignalSenders.remove(userId);
        if (sender != null) sender.close();
        CallMediaSession session = groupMediaSessions.remove(userId);
        pendingGroupSignals.remove(userId);
        groupPeersStarting.remove(userId);
        if (session != null) io.submit(() -> { try { session.close(); } catch (Exception ignored) { } });
        updateGroupCallParticipants();
        updateGroupMicrophoneButton();
    }

    void toggleGroupMicrophone() {
        boolean enabled = !groupMicrophoneEnabled;
        Map<CallMediaSession, Boolean> before = new java.util.LinkedHashMap<>();
        groupMediaSessions.values().forEach(session -> before.put(session, session.isMicrophoneEnabled()));
        try {
            for (CallMediaSession session : before.keySet()) {
                session.setMicrophoneEnabled(enabled);
                if (session.isMicrophoneEnabled() != enabled) throw new IllegalStateException("Piste audio indisponible.");
            }
            groupMicrophoneEnabled = enabled;
            updateGroupCallState(enabled ? "Votre microphone est activé." : "Votre microphone est coupé.");
        } catch (RuntimeException error) {
            before.forEach((session, previous) -> {
                try { session.setMicrophoneEnabled(previous); }
                catch (RuntimeException rollback) { error.addSuppressed(rollback); }
            });
            CALL_LOG.log(System.Logger.Level.WARNING, "Group microphone control failed", error);
            updateGroupCallState("Impossible de modifier le microphone : " + errorMessage(error));
        }
        updateGroupMicrophoneButton();
    }

    void updateGroupMicrophoneButton() {
        if (groupMuteButton == null) return;
        long enabled = groupMediaSessions.values().stream().filter(CallMediaSession::isMicrophoneEnabled).count();
        String text = groupMediaSessions.isEmpty()
                ? (groupMicrophoneEnabled ? "Micro activé à la connexion" : "Micro coupé à la connexion")
                : enabled == groupMediaSessions.size() ? "🎙 Micro activé"
                : enabled == 0 ? "🔇 Micro coupé" : "Micro : état partiel";
        groupMuteButton.setText(text);
        groupMuteButton.setAccessibleText(text);
        updateGroupCallParticipants();
    }

    void toggleGroupCamera() {
        if (!groupVideoEnabled) return;
        boolean enabled = !groupCameraActive;
        try {
            for (CallMediaSession session : groupMediaSessions.values()) session.setCameraEnabled(enabled);
            groupCameraActive = enabled;
            if (groupCameraButton != null) groupCameraButton.setText(enabled ? "▣ Caméra activée" : "Caméra coupée");
            updateGroupCallState(enabled ? "Votre caméra est activée." : "Votre caméra est coupée.");
        } catch (RuntimeException error) {
            updateGroupCallState("Impossible de modifier la caméra : " + errorMessage(error));
        }
    }

    void chooseGroupCamera() {
        long callId = activeGroupCallId;
        CompletableFuture<CallMediaSession.SharedMedia> devices = groupDevices;
        if (devices == null) {
            updateGroupCallState("La caméra est encore en cours d’initialisation.");
            return;
        }
        devices.whenComplete((media, error) -> onUi(() -> {
            if (activeGroupCallId != callId || groupDevices != devices) return;
            if (error != null) {
                updateGroupCallState("Caméra indisponible : " + throwableMessage(error));
                return;
            }
            if (media.cameraDevices().size() < 2) {
                updateGroupCallState("Aucune autre caméra n’est disponible.");
                return;
            }
            Optional<VideoDevice> choice = chooseCamera(media.cameraDevices(), media.cameraDevice(), groupCallStage);
            if (choice.isEmpty() || choice.get().equals(media.cameraDevice())) return;
            VideoDevice device = choice.get();
            media.switchCamera(device).whenComplete((ignored, switchError) -> onUi(() -> {
                if (activeGroupCallId != callId || groupDevices != devices) return;
                updateGroupCallState(switchError == null
                        ? "Caméra sélectionnée : " + device.getName()
                        : "Impossible d’ouvrir cette caméra : " + throwableMessage(switchError));
            }));
        }));
    }

    void chooseCallCamera() {
        long callId = activeCallId;
        CallMediaSession session = mediaSession;
        if (session == null) {
            if (callStateLabel != null) callStateLabel.setText("La caméra est encore en cours d’initialisation.");
            return;
        }
        if (session.cameraDevices().size() < 2) {
            if (callStateLabel != null) callStateLabel.setText("Aucune autre caméra n’est disponible.");
            return;
        }
        Optional<VideoDevice> choice = chooseCamera(session.cameraDevices(), session.cameraDevice(), callStage);
        if (choice.isEmpty() || choice.get().equals(session.cameraDevice())
                || activeCallId != callId || mediaSession != session) return;
        VideoDevice device = choice.get();
        session.switchCamera(device).whenComplete((ignored, error) -> onUi(() -> {
            if (activeCallId != callId || mediaSession != session || callStateLabel == null) return;
            callStateLabel.setText(error == null
                    ? "Caméra sélectionnée : " + device.getName()
                    : "Impossible d’ouvrir cette caméra : " + throwableMessage(error));
        }));
    }

    Optional<VideoDevice> chooseCamera(List<VideoDevice> cameras, VideoDevice selected, Window owner) {
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < cameras.size(); i++) labels.add((i + 1) + " · " + cameras.get(i).getName());
        int selectedIndex = cameras.indexOf(selected);
        ChoiceDialog<String> dialog = new ChoiceDialog<>(
                selectedIndex >= 0 ? labels.get(selectedIndex) : labels.get(0), labels);
        dialog.setTitle("Choisir la caméra");
        dialog.setHeaderText("Sélectionnez la caméra à utiliser pour l’appel.");
        dialog.setContentText("Caméra :");
        if (owner != null) dialog.initOwner(owner);
        return dialog.showAndWait().flatMap(label -> {
            int index = labels.indexOf(label);
            return index < 0 ? Optional.empty() : Optional.of(cameras.get(index));
        });
    }

    void updateGroupCallState(String message) {
        if (groupCallStateLabel != null) groupCallStateLabel.setText(message);
    }

    static String groupMediaLabel(String state) {
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "NEW", "CONNECTING" -> "Connexion en cours";
            case "CONNECTED" -> "Connecté";
            case "DISCONNECTED", "CLOSED" -> "Déconnecté";
            case "FAILED" -> "Échec de connexion";
            default -> "État inconnu";
        };
    }

    static Map<?, ?> groupCallData(Map<?, ?> data) {
        return data.get("call") instanceof Map<?, ?> call ? call : data;
    }

    void loadGroupParticipantNames() {
        long callId = activeGroupCallId;
        long conversation = activeGroupCallConversationId;
        run(() -> {
            try {
                List<Map<String, Object>> members = chat.groupMembers(account.token(), conversation);
                onUi(() -> {
                    if (activeGroupCallId != callId) return;
                    for (Map<String, Object> member : members) {
                        String name = text(member, "displayName");
                        if (name.isBlank()) name = text(member, "username");
                        if (!name.isBlank()) groupParticipantNames.put(number(member, "id"), name);
                    }
                    updateGroupCallParticipants();
                });
            } catch (Exception error) {
                onUi(() -> {
                    if (activeGroupCallId == callId)
                        updateGroupCallState("Identités des participants indisponibles : " + errorMessage(error));
                });
            }
        });
    }

    void updateGroupCallParticipants() {
        if (groupCallParticipantsLabel != null)
            groupCallParticipantsLabel.setText(groupParticipants.size() + " présent(s) dans l’appel · 10 maximum");
        if (groupVideoGrid == null) return;
        groupVideoGrid.getChildren().clear();
        CallMediaSession local = groupMediaSessions.values().stream().findFirst().orElse(null);
        for (long id : groupParticipants) {
            boolean self = id == account.userId();
            String name = self ? account.displayName() : groupParticipantNames.getOrDefault(id, "Identité en cours de chargement");
            Label avatar = new Label(self || groupParticipantNames.containsKey(id) ? initials(name) : "…");
            avatar.getStyleClass().add("group-participant-avatar");
            Label identity = new Label(name + (self ? " · Vous" : ""));
            identity.setWrapText(true);
            identity.getStyleClass().add("group-participant-name");
            Label presence = new Label("Présent dans l’appel");
            String state = self ? (groupMediaSessions.isEmpty() ? "Connexion en cours"
                    : groupMuteButton == null ? "Média local" : groupMuteButton.getText())
                    : groupMediaStates.getOrDefault(id, "Connexion en cours");
            Label media = new Label(state);
            media.setWrapText(true);
            media.getStyleClass().add("group-participant-media");
            VBox card = new VBox(8, avatar, identity, presence, media);
            card.setAlignment(Pos.CENTER);
            card.getStyleClass().add("group-participant");
            CallMediaSession session = self ? local : groupMediaSessions.get(id);
            if (groupVideoEnabled && session != null) {
                var video = self ? session.localPreview() : session.remoteVideo();
                if (video.getParent() instanceof javafx.scene.layout.Pane previous) previous.getChildren().remove(video);
                video.setMinSize(0, 0);
                video.setPrefSize(280, 158);
                video.setMaxSize(280, 158);
                card.getChildren().add(video);
            }
            groupVideoGrid.getChildren().add(card);
        }
    }

    void finishGroupCall(String message) {
        for (Map.Entry<Long, CallMediaSession> entry : groupMediaSessions.entrySet()) {
            CallMediaSession session = groupMediaSessions.remove(entry.getKey());
            if (session != null) io.submit(() -> { try { session.close(); } catch (Exception ignored) { } });
        }
        if (groupDevices != null) {
            // Runs after the session closes queued above, releasing camera and microphone.
            groupDevices.thenAccept(devices -> io.submit(devices::close));
            groupDevices = null;
        }
        groupSignalSenders.values().forEach(CallSignalSender::close);
        groupSignalSenders.clear();
        pendingGroupSignals.clear();
        groupPeersStarting.clear();
        groupVideoGrid = null;
        groupVideoEnabled = false;
        activeGroupCallId = -1; activeGroupCallConversationId = -1; activeGroupCallCreatorId = -1;
        groupParticipants.clear(); groupParticipantNames.clear(); groupMediaStates.clear();
        groupCallParticipantsLabel = null;
        groupMuteButton = null; groupCameraButton = null; groupMicrophoneEnabled = true; groupCameraActive = true;
        if (groupCallStage != null) { groupCallStage.setOnCloseRequest(null); groupCallStage.close(); groupCallStage = null; }
        groupCallStateLabel = null;
        if (!view.isClosed()) status(message);
    }

    void incomingCall(Map<?, ?> data) {
        long callId = number(data, "callId");
        String type = text(data, "type");
        if (incomingCallId == callId || activeCallId > 0 || callActionPending) return;
        incomingCallId = callId;
        pendingCallSignals.expectIncoming(callId);
        callPeerName = view.conversations.stream().filter(row -> number(row, "otherId") == number(data, "callerId"))
                .map(row -> text(row, "displayName")).filter(name -> !name.isBlank())
                .findFirst().orElse("Votre interlocuteur");
        pendingIncomingVideo = "VIDEO".equals(type);
        String label = pendingIncomingVideo ? "appel vidéo" : "appel audio";
        page.call("incomingCall", Long.toString(callId), label, callPeerName);
    }

    void callAccepted(Map<?, ?> data) {
        long callId = number(data, "callId");
        // Only the outgoing call owns this event; incoming acceptance uses its request result.
        if (activeCallId != callId) {
            pendingCallSignals.acceptedBeforeStart(callId);
            CALL_LOG.log(System.Logger.Level.DEBUG, "call={0} acceptance before start response", callId);
            return;
        }
        if (callStateLabel != null) callStateLabel.setText("Connexion à l’appel…");
        // The server permits SDP/ICE relay only after the call is ACCEPTED.
        if (mediaSession == null) startMedia(callId, "VIDEO".equals(text(data, "type")), false);
    }

    void startMedia(long callId, boolean video, boolean polite) {
        attachments.cancelVoiceRecording();
        if (mediaSession != null || mediaStarting || activeCallId != callId) return;
        mediaStarting = true;
        long revision = callRevision;
        // Device initialization may block while the OS opens the microphone/camera.
        // Keep it off the JavaFX Application Thread.
        io.submit(() -> {
            CallMediaSession created;
            try {
                attachments.voiceCapture().released().get(5, java.util.concurrent.TimeUnit.SECONDS);
                created = new CallMediaSession(video, polite, turnServer(callId, false),
                        payload -> callSignalSender.send(callId, payload),
                        state -> onUi(() -> {
                            if (activeCallId != callId || revision != callRevision) return;
                            if ("CONNECTED".equalsIgnoreCase(state)) startCallTimer();
                            String label = mediaState(state);
                            if (callStateLabel != null) {
                                callStateLabel.setText(label);
                                callStateLabel.getStyleClass().remove("call-error");
                                if (state.toUpperCase(Locale.ROOT).contains("FAIL")) callStateLabel.getStyleClass().add("call-error");
                            }
                            page.call("callState", label);
                        }));
            } catch (Exception error) {
                onUi(() -> {
                    if (activeCallId != callId || revision != callRevision) return;
                    run(() -> chat.endCall(account.token(), callId));
                    finishCall("Erreur d’accès au microphone/caméra : " + errorMessage(error));
                });
                return;
            }
            Platform.runLater(() -> {
                if (view.isClosed() || activeCallId != callId || revision != callRevision) {
                    io.submit(() -> { try { created.close(); } catch (Exception ignored) { } });
                    return;
                }
                mediaStarting = false;
                mediaSession = created;
                if (callCameraButton != null && video) callCameraButton.setDisable(false);
                CALL_LOG.log(System.Logger.Level.INFO, "call={0} media={1} ready", callId, created.diagnosticId());
                for (String pendingSignal : pendingCallSignals.drain(callId)) created.receive(pendingSignal);
                if (callStage != null && video) {
                    BorderPane pane = (BorderPane) callStage.getScene().getRoot();
                    StackPane preview = new StackPane(created.localPreview());
                    preview.setMinSize(160, 100);
                    preview.setPrefSize(160, 100);
                    preview.setMaxSize(160, 100);
                    StackPane videoArea = new StackPane(created.remoteVideo(), preview);
                    StackPane.setAlignment(preview, Pos.BOTTOM_RIGHT);
                    StackPane.setMargin(preview, new Insets(12));
                    pane.setCenter(videoArea);
                }
            });
        });
    }

    void receiveCallSignal(Map<?, ?> data) {
        long id = number(data, "callId");
        String payload = text(data, "payload");
        if (id == activeCallId && mediaSession != null) mediaSession.receive(payload);
        else {
            boolean buffered = pendingCallSignals.offer(id, payload);
            CALL_LOG.log(System.Logger.Level.INFO, "call={0} signal {1} before media ready; buffered={2}",
                    id, text(data, "signalType"), buffered);
        }
    }

    void openCallWindow(boolean video, String initialStatus) {
        if (callStage != null) {
            callStateLabel.setText(initialStatus);
            callStage.toFront();
            return;
        }
        callStateLabel = new Label(initialStatus);
        callStateLabel.getStyleClass().add("call-status");
        hangupButton = new Button("☎  Raccrocher");
        hangupButton.getStyleClass().add("hangup");
        hangupButton.setOnAction(event -> {
            hangupButton.setDisable(true);
            if (!view.isClosed()) this.endCall();
        });
        callCameraButton = new Button("Choisir la caméra");
        callCameraButton.getStyleClass().add("camera-picker");
        callCameraButton.setDisable(true);
        callCameraButton.setVisible(video);
        callCameraButton.setManaged(video);
        callCameraButton.setOnAction(event -> chooseCallCamera());
        HBox controls = new HBox(12, callCameraButton, hangupButton);
        controls.setAlignment(Pos.CENTER);
        BorderPane pane = new BorderPane();
        pane.getStyleClass().add("call-window");
        String name = callPeerName.isBlank() ? "Votre interlocuteur" : callPeerName;
        Label peerName = new Label(name);
        peerName.setWrapText(true);
        peerName.getStyleClass().add("call-name");
        Label avatar = new Label(initials(name));
        avatar.getStyleClass().add("call-avatar");
        VBox identity = new VBox(18, avatar, peerName, new Label(video ? "Appel vidéo" : "Appel audio"));
        identity.setAlignment(Pos.CENTER);
        pane.setCenter(identity);
        callDurationLabel = new Label();
        callDurationLabel.getStyleClass().add("call-duration");
        VBox footer = new VBox(16, callStateLabel, callDurationLabel, controls);
        footer.getStyleClass().add("call-footer");
        pane.setBottom(footer);
        callStage = new Stage();
        if (page.root().getScene() != null) callStage.initOwner(page.root().getScene().getWindow());
        callStage.setTitle("ChatFlow · " + (video ? "Appel vidéo" : "Appel audio"));
        Scene scene = new Scene(pane, video ? 820 : 440, video ? 560 : 400);
        scene.getStylesheets().add(getClass().getResource("/com/chaflow/client/calls.css").toExternalForm());
        callStage.setScene(scene);
        callStage.setMinWidth(360);
        callStage.setMinHeight(340);
        callStage.setOnCloseRequest(event -> {
            event.consume();
            if (activeCallId > 0 && !view.isClosed()) this.endCall();
            else finishCall("Appel fermé.");
        });
        javafx.stage.Window owner = callStage.getOwner();
        if (owner != null) {
            javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getScreensForRectangle(
                    owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight()).stream()
                    .findFirst().orElse(javafx.stage.Screen.getPrimary()).getVisualBounds();
            double width = Math.min(video ? 820 : 440, bounds.getWidth());
            double height = Math.min(video ? 590 : 430, bounds.getHeight());
            callStage.setWidth(width);
            callStage.setHeight(height);
            callStage.setX(Math.max(bounds.getMinX(), Math.min(owner.getX() + (owner.getWidth() - width) / 2,
                    bounds.getMaxX() - width)));
            callStage.setY(Math.max(bounds.getMinY(), Math.min(owner.getY() + (owner.getHeight() - height) / 2,
                    bounds.getMaxY() - height)));
        }
        callStage.show();
    }

    /** Starts once, when media first connects; a later reconnection does not reset it. */
    void startCallTimer() {
        if (callTimer != null || callDurationLabel == null) return;
        long connectedAt = System.nanoTime();
        callDurationLabel.setText(formatDuration(0));
        callTimer = new Timeline(new KeyFrame(Duration.millis(500), event ->
                callDurationLabel.setText(formatDuration((System.nanoTime() - connectedAt) / 1_000_000_000L))));
        callTimer.setCycleCount(Timeline.INDEFINITE);
        callTimer.play();
    }

    void stopCallTimer() {
        if (callTimer != null) callTimer.stop();
        callTimer = null;
        callDurationLabel = null;
    }

    static String formatDuration(long seconds) {
        return seconds < 3600
                ? String.format("%02d:%02d", seconds / 60, seconds % 60)
                : String.format("%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60);
    }

    void finishCall(String message) {
        callRevision++;
        stopCallTimer();
        mediaStarting = false;
        callActionPending = false;
        incomingCallId = -1;
        page.call("closeIncomingCall");
        activeCallId = -1;
        pendingCallSignals.clear();
        CallMediaSession closingMedia = mediaSession;
        mediaSession = null;
        if (closingMedia != null) io.submit(() -> { try { closingMedia.close(); } catch (Exception ignored) { } });
        if (groupCallStage != null) finishGroupCall("Session fermée.");
        if (callStage != null) {
            callStage.setOnCloseRequest(null);
            callStage.close();
            callStage = null;
        }
        callStateLabel = null;
        hangupButton = null;
        callCameraButton = null;
        if (!view.isClosed()) status(message);
    }

    static String initials(String name) {
        return java.util.Arrays.stream(name.trim().split("\\s+"))
                .limit(2).filter(word -> !word.isEmpty())
                .map(word -> word.substring(0, word.offsetByCodePoints(0, 1)))
                .collect(java.util.stream.Collectors.joining()).toUpperCase(Locale.ROOT);
    }

    static String mediaState(String state) {
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "NEW", "CONNECTING" -> "Connexion à l’appel…";
            case "CONNECTED" -> "Appel connecté";
            case "DISCONNECTED" -> "Connexion interrompue · Reconnexion…";
            case "FAILED" -> "Erreur de connexion · Vous pouvez raccrocher et réessayer";
            case "CLOSED" -> "Appel terminé";
            default -> "État de connexion : " + state;
        };
    }

    void callRequest(MessengerView.Request request) {
        long revision = callRevision;
        run(() -> {
            try {
                request.execute();
            } catch (Exception error) {
                onUi(() -> {
                    if (revision != callRevision) return;
                    callActionPending = false;
                    if (incomingCallId <= 0 && activeCallId <= 0) pendingCallSignals.clear();
                    page.call("incomingCallFailed");
                    status(errorMessage(error));
                });
            }
        });
    }


}
