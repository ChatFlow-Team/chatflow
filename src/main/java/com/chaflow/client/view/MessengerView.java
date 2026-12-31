
package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.chaflow.client.service.CallMediaSession;
import com.chaflow.client.service.CallSignalBuffer;
import com.chaflow.client.service.CallSignalSender;
import com.chaflow.client.service.MediaPermissionService;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.onvoid.webrtc.media.video.VideoDevice;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.FlowPane;
import javafx.geometry.Pos;
import javafx.geometry.Insets;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.IOException;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

public final class MessengerView {

    // PostgreSQL bigint identifiers must survive the trip through JavaScript without rounding.
    static final JsonMapper JSON = JsonMapper.builder()
            .enable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS)
            .build();

    private final SocketClient.AuthResult account;
    private final MessengerController messenger;
    private final ChatController chat;
    private final ExecutorService io;
    private final Runnable signedOut;
    private final LocalWebView page;
    private final MessengerContactsCoordinator contacts;
    private final MessengerGroupsCoordinator groups;
    private final MessengerAttachmentCoordinator attachments;
    private final MessengerConversationCoordinator conversationCoordinator;
    private final MessengerCallCoordinator calls;

    private SocketClient.EventConnection events;
    List<Map<String, Object>> conversations = List.of();
    long selectedId = -1;
    long selectionVersion;
    private boolean ready;
    private volatile boolean closed;
    private int pendingConversationRefreshes;
    private final Timeline presenceRefresh = new Timeline(new KeyFrame(Duration.seconds(3), event -> {
        if (selectedId >= 0 && pendingConversationRefreshes == 0) refreshConversations();
    }));

    public MessengerView(
            SocketClient.AuthResult account,
            MessengerController messenger,
            ChatController chat,
            ExecutorService io,
            Runnable signedOut
    ) {
        this.account = account;
        this.messenger = messenger;
        this.chat = chat;
        this.io = io;
        this.signedOut = signedOut;
        page = new LocalWebView("messenger.html", new MessengerActions(this));
        contacts = new MessengerContactsCoordinator(this);
        groups = new MessengerGroupsCoordinator(this);
        attachments = new MessengerAttachmentCoordinator(this);
        conversationCoordinator = new MessengerConversationCoordinator(this);
        calls = new MessengerCallCoordinator(this);
        // WebEngine defaults to false for window.confirm without a handler.
        page.root().getEngine().setConfirmHandler(message -> {
            if (closed || page.root().getScene() == null) return false;
            Alert dialog = new Alert(Alert.AlertType.CONFIRMATION, message,
                    ButtonType.YES, ButtonType.CANCEL);
            dialog.initOwner(page.root().getScene().getWindow());
            dialog.setTitle("ChatFlow");
            dialog.setHeaderText("Confirmer l’action");
            return dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.YES;
        });
    }

    public WebView root() {
        return page.root();
    }

    void initialize() {
        if (ready || closed) return;
        ready = true;

        page.call(
                "showIdentity",
                Long.toString(account.userId()),
                account.displayName(),
                account.username()
        );

        refresh();
        presenceRefresh.setCycleCount(Timeline.INDEFINITE);
        presenceRefresh.play();

        events = chat.listenEvents(
                account.token(),
                this::serverEvent,
                error -> onUi(() ->
                        page.call("liveConnectionFailed", SocketClient.message(error))
                )
        );
    }

    private void serverEvent(Map<String, Object> event) {
        String type = text(event, "event");
        if (calls.handleServerEvent(type, event)) return;
        switch (type) {
            case "CONNECTED" -> onUi(() -> { page.call("liveConnectionRestored"); refresh(); });
            case "GROUP_CONVERSATION_UPDATED" -> onUi(this::refreshConversations);
            case "MESSAGE_RECEIVED" -> {
                if (!(event.get("data") instanceof Map<?, ?> data)) return;
                long conversationId = number(data, "conversationId");
                onUi(() -> {
                    if (selectedId == conversationId) loadHistory();
                    else refreshConversations();
                });
            }
            default -> {
            }
        }
    }

    void refresh() {
        refreshConversations();
        contacts.refresh();
    }

    void refreshConversations() {
        conversationCoordinator.refreshConversations();
    }

    private void select(Map<String, Object> conversation) {
        conversationCoordinator.select(conversation);
    }

    void select(
            long id,
            String name,
            String username,
            String presence
    ) {
        conversationCoordinator.select(id, name, username, presence);
    }

    void loadHistory() {
        conversationCoordinator.loadHistory();
    }

    void refreshHistory() {
        conversationCoordinator.refreshHistory();
    }

    /** Stops delivering UI updates and returns the socket cleanup for a background thread. */
    public Runnable detach() {
        if (calls.hasActiveGroupCall()) calls.finishGroupCall("Session fermée.");
        closed = true;
        attachments.close();
        calls.closeSignaling();
        presenceRefresh.stop();
        calls.stopCallTimer();
        attachments.stopVoicePlayback();
        page.detach();
        CallMediaSession closingMedia = calls.detachMedia();
        SocketClient.EventConnection connection = events;
        events = null;
        return () -> {
            attachments.deleteTemporaryFiles();
            if (connection != null) connection.close();
            if (closingMedia != null) { try { closingMedia.close(); } catch (Exception ignored) { } }
        };
    }

    void onUi(Runnable action) {
        Platform.runLater(() -> {
            if (!closed) action.run();
        });
    }

    void status(String message) {
        page.call("showStatus", message);
    }

    void run(Request request) {
        if (closed) return;
        io.submit(() -> {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                request.execute();
            } catch (Exception error) {
                onUi(() -> status(errorMessage(error)));
            }
        });
    }

    static String errorMessage(Exception error) {
        return SocketClient.message(error);
    }

    static String text(Map<?, ?> row, String key) {
        return Objects.toString(row.get(key), "");
    }

    static long number(Map<?, ?> row, String key) {
        return row.get(key) instanceof Number value
                ? value.longValue()
                : -1;
    }

    static long parseLong(Object value) {
        try { return Long.parseLong(Objects.toString(value, "")); }
        catch (NumberFormatException ignored) { return -1; }
    }

    @FunctionalInterface
    interface Request {
        void execute() throws IOException;
    }

    SocketClient.AuthResult account() {
        return account;
    }

    MessengerController messenger() {
        return messenger;
    }

    ChatController chat() {
        return chat;
    }

    ExecutorService executor() {
        return io;
    }

    LocalWebView page() {
        return page;
    }

    long selectedConversationId() {
        return selectedId;
    }

    long selectionVersion() {
        return selectionVersion;
    }

    boolean isSelectionVersion(long version) {
        return selectionVersion == version;
    }

    boolean isClosed() {
        return closed;
    }

    boolean microphoneReserved() {
        return calls.microphoneReserved();
    }

    boolean callActionOrCallActive() {
        return calls.callActionOrCallActive();
    }

    void clearSelectedConversation(long conversationId) {
        if (selectedId == conversationId) {
            selectedId = -1;
            page.call("clearSelectedConversation");
        }
    }

    void incrementPendingConversationRefreshes() {
        pendingConversationRefreshes++;
    }

    void decrementPendingConversationRefreshes() {
        pendingConversationRefreshes--;
    }

    MessengerContactsCoordinator contacts() {
        return contacts;
    }

    MessengerGroupsCoordinator groups() {
        return groups;
    }

    MessengerAttachmentCoordinator attachments() {
        return attachments;
    }

    MessengerConversationCoordinator conversationCoordinator() {
        return conversationCoordinator;
    }

    MessengerCallCoordinator calls() {
        return calls;
    }

    void logout() {
        if (!closed) signedOut.run();
    }
}
