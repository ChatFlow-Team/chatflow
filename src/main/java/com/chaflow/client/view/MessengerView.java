
package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.chaflow.client.service.CallMediaSession;
import com.chaflow.client.service.MediaPermissionService;
import com.chaflow.shared.AttachmentFiles;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

public final class MessengerView {

    // PostgreSQL bigint identifiers must survive the trip through JavaScript without rounding.
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS)
            .build();

    private final SocketClient.AuthResult account;
    private final MessengerController messenger;
    private final ChatController chat;
    private final ExecutorService io;
    private final Runnable signedOut;
    private final LocalWebView page;

    private SocketClient.EventConnection events;
    private List<Map<String, Object>> conversations = List.of();
    private long selectedId = -1;
    private long selectionVersion;
    private long searchVersion;
    private boolean ready;
    private boolean closed;
    private int pendingConversationRefreshes;
    private long activeCallId = -1;
    private boolean pendingIncomingVideo;
    private CallMediaSession mediaSession;
    private Stage callStage;
    private Label callStateLabel;
    private Button hangupButton;
    private final java.util.List<String> pendingCallSignals = new java.util.ArrayList<>();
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
        page = new LocalWebView("messenger.html", new Actions());
    }

    public WebView root() {
        return page.root();
    }

    private void initialize() {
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
        switch (text(event, "event")) {
            case "CONNECTED" -> onUi(() -> { page.call("liveConnectionRestored"); refresh(); });
            case "MESSAGE_RECEIVED" -> {
                if (!(event.get("data") instanceof Map<?, ?> data)) return;
                long conversationId = number(data, "conversationId");
                onUi(() -> {
                    if (selectedId == conversationId) loadHistory();
                    else refreshConversations();
                });
            }
            case "CALL_INCOMING" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> incomingCall(data));
            }
            case "CALL_ACCEPTED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> callAccepted(data));
            }
            case "CALL_REJECTED" -> onUi(() -> finishCall("Appel refusé."));
            case "CALL_ENDED" -> onUi(() -> finishCall("L’appel est terminé."));
            case "CALL_SIGNAL" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> receiveCallSignal(data));
            }
            default -> {
            }
        }
    }

    private void refresh() {
        refreshConversations();
        run(() -> {
            String friends = JSON.writeValueAsString(
                    messenger.friends(account.token())
            );

            String requests = JSON.writeValueAsString(
                    messenger.friendRequests(account.token())
            );

            onUi(() -> page.call("showContacts", friends, requests));
        });
    }

    private void refreshConversations() {
        pendingConversationRefreshes++;
        run(() -> {
            try {
                List<Map<String, Object>> rows = messenger.conversations(account.token());
                String json = JSON.writeValueAsString(rows);
                onUi(() -> {
                    if (!conversations.equals(rows)) {
                        conversations = rows;
                        page.call("updateConversations", json);
                    }

                    if (selectedId < 0 && !rows.isEmpty()) {
                        select(rows.getFirst());
                    }
                });
            } finally {
                onUi(() -> pendingConversationRefreshes--);
            }
        });
    }

    private void select(Map<String, Object> conversation) {
        long id = number(conversation, "id");
        String name = text(conversation, "displayName");

        select(
                id,
                name,
                text(conversation, "username"),
                text(conversation, "status")
        );
    }

    private void select(
            long id,
            String name,
            String username,
            String presence
    ) {
        selectedId = id;
        selectionVersion++;
        status("");

        page.call(
                "selectConversation",
                Long.toString(id),
                name.isBlank() ? "Conversation n° " + id : name,
                username,
                presence
        );

        loadHistory();
    }

    private void loadHistory() {
        long id = selectedId;
        long version = selectionVersion;
        run(() -> {
            try {
                String payload = JSON.writeValueAsString(chat.messages(account.token(), id));
                onUi(() -> {
                    if (selectionVersion == version) page.call("showMessages", Long.toString(id), payload);
                    refreshConversations();
                });
            } catch (IOException error) {
                onUi(() -> {
                    if (selectionVersion == version) {
                        page.call("historyFailed", Long.toString(id));
                        status(errorMessage(error));
                    }
                });
            }
        });
    }

    public final class Actions {
        public void ready() {
            initialize();
        }

        public void select(String id) {
            conversations.stream()
                    .filter(row ->
                            Long.toString(number(row, "id")).equals(id)
                    )
                    .findFirst()
                    .ifPresent(MessengerView.this::select);
        }

        public void search(String query, boolean keepStatus) {
            long version = ++searchVersion;

            if (query.length() < 2) {
                status("Saisissez au moins deux caractères.");
                return;
            }

            if (!keepStatus) {
                status("");
            }

            run(() -> {
                try {
                    String payload = JSON.writeValueAsString(
                            messenger.search(account.token(), query)
                    );

                    onUi(() -> {
                        if (searchVersion == version) {
                            page.call("showSearch", payload);
                        }
                    });

                } catch (IOException error) {
                    onUi(() -> {
                        if (searchVersion == version) {
                            status(errorMessage(error));
                        }
                    });
                }
            });
        }

        public void cancelSearch() {
            searchVersion++;
            status("");
        }

        public void openDirect(
                String userId,
                String name,
                String username,
                String presence
        ) {
            long version = ++selectionVersion;

            run(() -> {
                long id = chat.openDirect(
                        account.token(),
                        Long.parseLong(userId)
                );

                onUi(() -> {
                    if (selectionVersion == version) {
                        searchVersion++;
                        page.call("clearSearch");

                        MessengerView.this.select(
                                id,
                                name,
                                username,
                                presence
                        );
                    } else {
                        refreshConversations();
                    }
                });
            });
        }

        public void changeContact(String action, String personId) {
            run(() -> {
                long id = Long.parseLong(personId);

                String feedback = switch (action) {

                    case "add" ->
                            text(
                                    messenger.friendRequest(account.token(), id),
                                    "message"
                            );

                    case "remove" -> {
                        messenger.removeFriend(account.token(), id);
                        yield "Contact retiré.";
                    }

                    case "accept", "decline" -> {
                        messenger.respond(
                                account.token(),
                                id,
                                "accept".equals(action)
                        );

                        yield "Demande traitée.";
                    }

                    default ->
                            throw new IllegalArgumentException("Action inconnue.");
                };

                onUi(() -> {
                    status(feedback);
                    page.call("refreshSearch");
                    refresh();
                });
            });
        }

        public void send(String body) {
            long id = selectedId;
            if (id < 0) return;
            run(() -> {
                try {
                    chat.sendMessage(account.token(), id, body);
                    onUi(() -> {
                        page.call(
                                "messageFinished",
                                Long.toString(id),
                                body,
                                true
                        );

                        status("");

                        if (selectedId == id) {
                            loadHistory();
                        } else {
                            refreshConversations();
                        }
                    });
                } catch (IOException error) {
                    onUi(() -> {
                        page.call(
                                "messageFinished",
                                Long.toString(id),
                                body,
                                false
                        );

                        status(errorMessage(error));
                    });
                }
            });
        }

        public void upload(String conversationId, String filename, String contentType, String base64Data) {
            status("Envoi de « " + filename + " »…");
            run(() -> {
                try {
                    long id = Long.parseLong(conversationId);

                    if (id <= 0) {
                        throw new IllegalArgumentException(
                                "Sélectionnez une conversation."
                        );
                    }

                    // 12 Mio de données binaires correspondent à 16 777 216
                    // caractères Base64 au maximum.
                    if (base64Data == null || base64Data.length() > 16_777_216) {
                        throw new IllegalArgumentException(
                                "Fichier trop volumineux (maximum 12 Mo)."
                        );
                    }

                    chat.uploadAttachment(
                            account.token(),
                            id,
                            filename,
                            contentType,
                            base64Data
                    );

                    // true indique que l'envoi a réussi.
                    onUi(() -> {
                        page.call(
                                "attachmentFinished",
                                "Fichier envoyé avec succès : " + filename,
                                true
                        );

                        // Ne pas ajouter status("") ici.
                        // Cela effacerait immédiatement la notification verte.

                        if (selectedId == id) {
                            loadHistory();
                        } else {
                            refreshConversations();
                        }
                    });
                } catch (Exception error) {
                    String prefix =
                            error instanceof IOException
                                    && !(error instanceof SocketClient.ServerException)
                                    ? "Envoi non confirmé. Vérifiez l’historique avant de réessayer. "
                                    : "Envoi refusé : ";

                    String finalMessage = prefix + transferError(error);

                    // false indique que l'envoi a échoué.
                    // JavaScript peut alors conserver le fichier et proposer
                    // le bouton Réessayer.
                    onUi(() -> page.call(
                            "attachmentFinished",
                            finalMessage,
                            false
                    ));
                }
            });
        }

        public void previewAttachment(String blobId) {
            run(() -> {
                try {
                    Map<String, Object> result =
                            chat.downloadAttachment(
                                    account.token(),
                                    Long.parseLong(blobId)
                            );

                    String mime = Objects.toString(
                            result.get("contentType"),
                            "application/octet-stream"
                    );

                    if (!mime.startsWith("image/")) return;
                    String data = Objects.toString(result.get("data"), "");
                    onUi(() -> page.call("showAttachmentPreview", blobId, mime, data));
                } catch (Exception error) {
                    onUi(() -> status("Aperçu indisponible : " + transferError(error)));
                }
            });
        }

        public void downloadAttachment(String blobId) {
            status("Téléchargement de la pièce jointe…");

            run(() -> {
                try {
                    Map<String, Object> result =
                            chat.downloadAttachment(
                                    account.token(),
                                    Long.parseLong(blobId)
                            );

                    byte[] bytes = Base64.getDecoder().decode(
                            Objects.toString(result.get("data"), "")
                    );

                    String filename = Path.of(
                            Objects.toString(result.get("filename"), "fichier")
                                    .replace('\\', '/')
                    ).getFileName().toString();

                    onUi(() -> {
                        try {
                            chooseDownload(blobId, filename, bytes);
                        } catch (RuntimeException error) {
                            downloadFinished(blobId, "Impossible d’ouvrir la fenêtre d’enregistrement. Réessayez.");
                        }
                    });
                } catch (Exception error) {
                    onUi(() -> downloadFinished(blobId, "Téléchargement impossible : " + transferError(error)));
                }
            });
        }

        public void startCall(String type) {
            boolean video = "VIDEO".equalsIgnoreCase(type);
            if (!MediaPermissionService.request(page.root().getScene() == null ? null
                    : page.root().getScene().getWindow(), video)) {
                status(video ? "Autorisation de la caméra et du microphone refusée. Appel annulé."
                        : "Autorisation du microphone refusée. Appel annulé.");
                return;
            }
            Map<String, Object> conversation = conversations.stream()
                    .filter(row -> number(row, "id") == selectedId).findFirst().orElse(null);
            if (conversation == null || number(conversation, "otherId") <= 0) {
                status("Ouvrez une conversation privée avant de lancer un appel.");
                return;
            }
            long recipient = number(conversation, "otherId");
            run(() -> {
                Map<String, Object> result = chat.startCall(account.token(), recipient, type);
                long callId = number(result, "callId");
                onUi(() -> {
                    activeCallId = callId;
                    openCallWindow("VIDEO".equals(type), "Appel en cours…");
                    status("Appel lancé. En attente de réponse…");
                });
            });
        }

        public void acceptCall(String callId) {
            boolean video = pendingIncomingVideo;
            if (!MediaPermissionService.request(page.root().getScene() == null ? null
                    : page.root().getScene().getWindow(), video)) {
                run(() -> chat.rejectCall(account.token(), Long.parseLong(callId)));
                status(video ? "Autorisations caméra/microphone refusées. Appel rejeté."
                        : "Autorisation du microphone refusée. Appel rejeté.");
                return;
            }
            run(() -> {
                Map<String, Object> result = chat.acceptCall(account.token(), Long.parseLong(callId));
                onUi(() -> {
                    activeCallId = number(result, "callId");
                    openCallWindow("VIDEO".equals(text(result, "type")), "Connexion à l’appel…");
                    startMedia(activeCallId, "VIDEO".equals(text(result, "type")), true);
                });
            });
        }

        public void rejectCall(String callId) {
            run(() -> chat.rejectCall(account.token(), Long.parseLong(callId)));
        }

        public void endCall() {
            long id = activeCallId;
            if (id <= 0) { finishCall("Appel terminé."); return; }
            run(() -> chat.endCall(account.token(), id));
            finishCall("Appel terminé.");
        }

        public void logout() {
            if (closed) return;
            signedOut.run();
        }
    }

    private void incomingCall(Map<?, ?> data) {
        long callId = number(data, "callId");
        String type = text(data, "type");
        pendingIncomingVideo = "VIDEO".equals(type);
        String label = pendingIncomingVideo ? "appel vidéo" : "appel audio";
        page.call("incomingCall", Long.toString(callId), label);
    }

    private void callAccepted(Map<?, ?> data) {
        long callId = number(data, "callId");
        if (activeCallId != callId) {
            activeCallId = callId;
            boolean video = "VIDEO".equals(text(data, "type"));
            openCallWindow(video, "Connexion à l’appel…");
        }
        // The server permits SDP/ICE relay only after the call is ACCEPTED.
        if (mediaSession == null) startMedia(callId, "VIDEO".equals(text(data, "type")), false);
    }

    private void startMedia(long callId, boolean video, boolean polite) {
        // Device initialization may block while the OS opens the microphone/camera.
        // Keep it off the JavaFX Application Thread.
        io.submit(() -> {
            CallMediaSession created;
            try {
                created = new CallMediaSession(video, polite,
                        payload -> run(() -> chat.signalCall(account.token(), callId,
                                CallMediaSession.signalType(payload), payload)),
                        state -> onUi(() -> {
                            if (callStateLabel != null) callStateLabel.setText(state);
                            page.call("callState", state);
                        }));
            } catch (Exception error) {
                onUi(() -> finishCall("Accès au microphone/caméra impossible. Vérifiez les autorisations et la disponibilité des appareils : " + errorMessage(error)));
                return;
            }
            Platform.runLater(() -> {
                if (closed || activeCallId != callId) {
                    io.submit(() -> { try { created.close(); } catch (Exception ignored) { } });
                    return;
                }
                mediaSession = created;
                for (String pendingSignal : java.util.List.copyOf(pendingCallSignals)) created.receive(pendingSignal);
                pendingCallSignals.clear();
                if (callStage != null && video) {
                    BorderPane pane = (BorderPane) callStage.getScene().getRoot();
                    pane.setCenter(created.remoteVideo());
                    HBox footer = new HBox(12, created.localPreview(), callStateLabel, hangupButton);
                    footer.setStyle("-fx-alignment: center; -fx-padding: 12;");
                    pane.setBottom(footer);
                }
            });
        });
    }

    private void receiveCallSignal(Map<?, ?> data) {
        if (number(data, "callId") != activeCallId) return;
        String payload = text(data, "payload");
        if (mediaSession == null) pendingCallSignals.add(payload);
        else mediaSession.receive(payload);
    }

    private void openCallWindow(boolean video, String initialStatus) {
        if (callStage != null) callStage.close();
        callStateLabel = new Label(initialStatus);
        hangupButton = new Button("Raccrocher");
        hangupButton.setOnAction(event -> {
            if (!closed) new Actions().endCall();
        });
        BorderPane pane = new BorderPane();
        pane.setStyle("-fx-background-color: #191b32; -fx-padding: 18;");
        if (video) pane.setCenter(new Label("Initialisation de la vidéo…"));
        else pane.setCenter(new Label("Appel audio ChatFlow"));
        HBox footer = new HBox(12, callStateLabel, hangupButton);
        footer.setStyle("-fx-alignment: center; -fx-padding: 12;");
        pane.setBottom(footer);
        callStage = new Stage();
        callStage.setTitle("ChatFlow · Appel");
        callStage.setScene(new Scene(pane, video ? 820 : 420, video ? 560 : 220));
        callStage.setOnCloseRequest(event -> {
            event.consume();
            if (activeCallId > 0 && !closed) new Actions().endCall();
            else finishCall("Appel fermé.");
        });
        callStage.show();
    }

    private void finishCall(String message) {
        activeCallId = -1;
        pendingCallSignals.clear();
        CallMediaSession closingMedia = mediaSession;
        mediaSession = null;
        if (closingMedia != null) io.submit(() -> { try { closingMedia.close(); } catch (Exception ignored) { } });
        if (callStage != null) {
            callStage.setOnCloseRequest(null);
            callStage.close();
            callStage = null;
        }
        callStateLabel = null;
        hangupButton = null;
        if (!closed) status(message);
    }

    private void chooseDownload(
            String blobId,
            String filename,
            byte[] bytes
    ) {
        int dot = filename.lastIndexOf('.');

        String extension =
                dot > 0 && dot < filename.length() - 1
                        ? filename.substring(dot)
                        : "";

        FileChooser chooser = new FileChooser();

        chooser.setTitle("Enregistrer la pièce jointe");
        chooser.setInitialFileName(filename);

        if (!extension.isEmpty()) {
            chooser.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter(
                            "Fichiers " + extension,
                            "*" + extension
                    )
            );
        }

        java.io.File destination = chooser.showSaveDialog(
                page.root().getScene() == null
                        ? null
                        : page.root().getScene().getWindow()
        );

        if (destination == null) {
            downloadFinished(blobId, "Téléchargement annulé.");
            return;
        }

        Path target =
                !extension.isEmpty()
                        && !destination.getName()
                        .toLowerCase(Locale.ROOT)
                        .endsWith(extension.toLowerCase(Locale.ROOT))
                        ? destination.toPath().resolveSibling(
                        destination.getName() + extension
                )
                        : destination.toPath();

        run(() -> {
            boolean exists = Files.exists(target);
            onUi(() -> {
                if (exists) {
                    Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION,
                            "Le fichier « " + target.getFileName() + " » existe déjà. Le remplacer ?",
                            ButtonType.YES, ButtonType.CANCEL);
                    confirmation.setTitle("Confirmer le remplacement");
                    confirmation.setHeaderText(null);
                    if (page.root().getScene() != null) confirmation.initOwner(page.root().getScene().getWindow());
                    if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.YES) {
                        downloadFinished(blobId, "Enregistrement annulé.");
                        return;
                    }
                }
                saveDownload(blobId, target, bytes, exists);
            });
        });
    }

    private void saveDownload(
            String blobId,
            Path target,
            byte[] bytes,
            boolean replace
    ) {
        run(() -> {
            try {
                AttachmentFiles.save(target, bytes, replace);

                onUi(() -> downloadFinished(
                        blobId,
                        "Fichier enregistré : " + target.getFileName()
                ));

            } catch (Exception error) {
                error.printStackTrace();

                String cleanup =
                        error.getSuppressed().length > 0
                                ? " Un fichier temporaire n’a pas pu être nettoyé dans le dossier choisi."
                                : "";

                onUi(() -> downloadFinished(
                        blobId,
                        localFileError(error) + cleanup
                ));
            }
        });
    }

    private void downloadFinished(String blobId, String message) {
        page.call("attachmentDownloadFinished", blobId, message);
    }

    private static String transferError(Exception error) {
        if (error instanceof java.net.SocketTimeoutException) return "Le serveur ne répond pas dans le délai prévu.";
        if (error instanceof java.net.ConnectException) return "Impossible de joindre le serveur.";
        if (error instanceof java.net.SocketException) return "La connexion a été interrompue.";
        if ("Server closed the connection.".equals(error.getMessage())) return "Le serveur a fermé la connexion.";
        return errorMessage(error);
    }

    private static String localFileError(Exception error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException) return "Enregistrement impossible : accès refusé au dossier choisi.";
        if (error instanceof NoSuchFileException) return "Enregistrement impossible : le dossier choisi est introuvable.";
        if (error instanceof FileAlreadyExistsException) return "Le fichier existe déjà. Choisissez un autre nom ou confirmez son remplacement.";
        if (error instanceof AtomicMoveNotSupportedException) return "Remplacement impossible sur ce support. Choisissez un autre dossier.";
        return "Enregistrement impossible. Vérifiez les droits et l’espace disque du dossier choisi.";
    }

    /** Stops delivering UI updates and returns the socket cleanup for a background thread. */
    public Runnable detach() {
        closed = true;
        presenceRefresh.stop();
        page.detach();
        CallMediaSession closingMedia = mediaSession;
        mediaSession = null;
        if (callStage != null) { callStage.setOnCloseRequest(null); callStage.close(); callStage = null; }
        SocketClient.EventConnection connection = events;
        events = null;
        return () -> {
            if (connection != null) connection.close();
            if (closingMedia != null) { try { closingMedia.close(); } catch (Exception ignored) { } }
        };
    }

    private void onUi(Runnable action) {
        Platform.runLater(() -> {
            if (!closed) action.run();
        });
    }

    private void status(String message) {
        page.call("showStatus", message);
    }

    private void run(Request request) {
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

    private static String errorMessage(Exception error) {
        return SocketClient.message(error);
    }

    private static String text(Map<?, ?> row, String key) {
        return Objects.toString(row.get(key), "");
    }

    private static long number(Map<?, ?> row, String key) {
        return row.get(key) instanceof Number value
                ? value.longValue()
                : -1;
    }

    @FunctionalInterface
    private interface Request {
        void execute() throws IOException;
    }
}
