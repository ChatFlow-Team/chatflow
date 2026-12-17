
package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.shared.AttachmentFiles;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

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

import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.Base64;
import java.util.Locale;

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
            case "CONNECTED" -> onUi(this::refresh);
            case "MESSAGE_RECEIVED" -> {
                if (!(event.get("data") instanceof Map<?, ?> data)) return;
                long conversationId = number(data, "conversationId");
                onUi(() -> {
                    if (selectedId == conversationId) {
                        loadHistory();
                    } else {
                        refreshConversations();
                    }
                });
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
        run(() -> {
            List<Map<String, Object>> rows =
                    messenger.conversations(account.token());

            String json = JSON.writeValueAsString(rows);
            onUi(() -> {
                conversations = rows;
                page.call("updateConversations", json);

                if (selectedId < 0 && !rows.isEmpty()) {
                    select(rows.getFirst());
                }
            });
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

        public void logout() {
            if (closed) return;
            signedOut.run();
        }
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
        page.detach();
        SocketClient.EventConnection connection = events;
        events = null;
        return () -> {
            if (connection != null) connection.close();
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

    private static String text(Map<String, Object> row, String key) {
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