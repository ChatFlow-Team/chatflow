
package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.chaflow.client.service.CallMediaSession;
import com.chaflow.client.service.CallSignalBuffer;
import com.chaflow.client.service.CallSignalSender;
import com.chaflow.client.service.MediaPermissionService;
import com.chaflow.client.service.PdfPreviewService;
import com.chaflow.client.service.VoiceRecordingService;
import com.chaflow.shared.AttachmentFiles;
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
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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
    private final PdfPreviewService pdfPreviews;
    private PdfDocumentView pdfDocument;
    private PdfDocumentView pdfDraftDocument;
    private final Set<Path> voicePreviews = ConcurrentHashMap.newKeySet();
    private final VoiceRecordingService voiceCapture = new VoiceRecordingService();
    private VoiceRecordingService.Clip voiceClip;
    private Path voiceDraftPreview;
    private String voiceConversation;
    private long voiceRevision;
    private final Runnable signedOut;
    private final LocalWebView page;

    private SocketClient.EventConnection events;
    private List<Map<String, Object>> conversations = List.of();
    private long selectedId = -1;
    private long selectionVersion;
    private long searchVersion;
    private boolean ready;
    private volatile boolean closed;
    private int pendingConversationRefreshes;
    private volatile long activeCallId = -1;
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
    private volatile long activeGroupCallId = -1;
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
    /** Devices of the current group call, shared by all of its peers. FX-thread confined. */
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
        pdfPreviews = new PdfPreviewService(id -> chat.downloadAttachment(account.token(), id));
        callSignalSender = new CallSignalSender(id -> !closed && activeCallId == id,
                (id, type, payload) -> chat.signalCall(account.token(), id, type, payload),
                (id, error) -> onUi(() -> {
                    if (activeCallId == id) status("Signalisation d’appel : " + errorMessage(error));
                }));
        page = new LocalWebView("messenger.html", new Actions());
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
            case "GROUP_CONVERSATION_UPDATED" -> onUi(this::refreshConversations);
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
            case "CALL_REJECTED", "CALL_ENDED" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> {
                    long id = number(data, "callId");
                    if (id == activeCallId || id == incomingCallId) finishCall(
                            "CALL_REJECTED".equals(text(event, "event")) ? "Appel refusé." : "L’appel est terminé.");
                    // Sent to both sides on hang-up, so this also runs for the user who hung up.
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
                    if (number(groupCallData(data), "callId") == activeGroupCallId)
                        finishGroupCall("L’appel de groupe est terminé.");
                });
            }
            case "GROUP_CALL_SIGNAL" -> {
                if (event.get("data") instanceof Map<?, ?> data) onUi(() -> receiveGroupSignal(data));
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

                    if (selectedId > 0 && rows.stream().noneMatch(row -> number(row, "id") == selectedId)) {
                        selectedId = -1;
                        page.call("clearSelectedConversation");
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
        pdfPreviews.cancelThumbnails();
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
                if (error instanceof SocketClient.ServerException) pdfPreviews.invalidateAll();
                onUi(() -> {
                    if (selectionVersion == version) {
                        page.call("historyFailed", Long.toString(id));
                        status(errorMessage(error));
                    }
                });
            }
        });
    }

    private void refreshHistory() {
        if (selectedId > 0) loadHistory();
    }

    public final class Actions {
        public void startVoiceRecording(String conversationId) {
            if (closed || selectedId <= 0 || !Long.toString(selectedId).equals(conversationId))
                throw new IllegalStateException("Sélectionnez une conversation.");
            if (activeCallId > 0 || activeGroupCallId > 0 || incomingCallId > 0 || callActionPending || mediaStarting)
                throw new IllegalStateException("Microphone réservé à l’appel.");
            if (voiceConversation != null) throw new IllegalStateException("Terminez le message vocal actuel.");
            if (!MediaPermissionService.request(page.root().getScene().getWindow(), false, account.userId()))
                throw new IllegalStateException("Autorisation du microphone refusée.");
            if (closed || activeCallId > 0 || activeGroupCallId > 0 || incomingCallId > 0 || callActionPending)
                throw new IllegalStateException("Microphone réservé à l’appel.");
            long revision = ++voiceRevision;
            voiceConversation = conversationId;
            try { voiceCapture.start(() -> onUi(() -> {
                if (voiceRevision == revision) page.call("voiceRecordingStarted");
            })).thenApply(clip -> {
                try { return Map.entry(clip, createAudioPreview(clip.wav(), ".wav")); }
                catch (IOException error) { throw new java.util.concurrent.CompletionException(error); }
            }).whenComplete((preview, error) -> onUi(() -> {
                if (voiceRevision != revision) {
                    if (preview != null) new Actions().releaseAudioPreview(preview.getValue().toUri().toString());
                    return;
                }
                if (error != null) { voiceConversation = null; page.call("nativeVoiceRecordingFailed", "Enregistrement impossible. Vérifiez le microphone et ses permissions."); }
                else {
                    voiceClip = preview.getKey(); voiceDraftPreview = preview.getValue();
                    page.call("voiceRecordingReady", voiceClip.seconds(), voiceDraftPreview.toUri().toString());
                }
            })); } catch (RuntimeException error) { voiceConversation = null; throw error; }
        }
        public void stopVoiceRecording() { voiceCapture.stop(); }
        public void cancelVoiceRecording() { cancelVoice(); }
        public void sendVoiceRecording() {
            if (voiceClip == null || voiceConversation == null) return;
            var clip = voiceClip; String conversation = voiceConversation;
            voiceClip = null; voiceConversation = null;
            releaseVoiceDraft();
            run(() -> {
                String encoded = Base64.getEncoder().encodeToString(clip.wav());
                onUi(() -> {
                    page.call("nativeVoiceRecordingSending");
                    new Actions().upload(conversation, "message-vocal-" + System.currentTimeMillis() + ".wav", "audio/wav", encoded);
                });
            });
        }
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

        public void createGroup(String name, String memberIdList) {
            run(() -> {
                try {
                    List<Long> ids = resolveContactIds(memberIdList);
                    if (ids.isEmpty()) throw new IllegalArgumentException("Sélectionnez au moins un contact existant.");
                    Map<String,Object> created = chat.createGroup(account.token(), name, ids);
                    long id = number(created, "conversationId");
                    String groupName = text(created, "displayName");
                    onUi(() -> {
                        refreshConversations();
                        MessengerView.this.select(id, groupName, "", "GROUPE");
                        status("Groupe « " + groupName + " » créé.");
                    });
                } catch (Exception error) { onUi(() -> status("Création du groupe impossible : " + errorMessage(error))); }
            });
        }

        public void addGroupMember(String conversationId, String userId) {
            run(() -> {
                try {
                    long id = Long.parseLong(conversationId), target = Long.parseLong(userId);
                    Map<String,Object> member = chat.addGroupMember(account.token(), id, target);
                    String updatedMembers = JSON.writeValueAsString(chat.groupMembers(account.token(), id));
                    onUi(() -> {
                        refreshConversations();
                        page.call("showGroupMembers", updatedMembers);
                        page.call("closeAddGroupMemberDialog");
                        status(text(member, "displayName") + " a été ajouté au groupe.");
                    });
                } catch (Exception error) { onUi(() -> status("Ajout du membre impossible : " + errorMessage(error))); }
            });
        }

        public void loadGroupMembers(String conversationId) {
            run(() -> {
                try {
                    long id=Long.parseLong(conversationId);
                    List<Map<String,Object>> members=chat.groupMembers(account.token(),id);
                    String payload=JSON.writeValueAsString(members);
                    onUi(() -> page.call("showGroupMembers",payload));
                } catch(Exception error) { onUi(() -> status("Impossible de charger les membres : "+errorMessage(error))); }
            });
        }

        public void loadGroupContacts(String conversationId) {
            run(() -> {
                try {
                    List<Map<String,Object>> contacts = chat.friends(account.token());
                    List<Map<String,Object>> members = chat.groupMembers(account.token(), Long.parseLong(conversationId));
                    Set<String> existing = new HashSet<>();
                    for (Map<String,Object> member : members) existing.add(String.valueOf(member.get("id")));
                    contacts.removeIf(contact -> existing.contains(String.valueOf(contact.get("id"))));
                    String payload = JSON.writeValueAsString(contacts);
                    onUi(() -> page.call("showGroupContactChoices", payload));
                } catch (Exception error) { onUi(() -> status("Impossible de charger les contacts : " + errorMessage(error))); }
            });
        }

        public void renameGroup(String conversationId, String name) {
            run(() -> {
                try {
                    long id = Long.parseLong(conversationId);
                    Map<String,Object> updated = chat.renameGroup(account.token(), id, name);
                    if (!Boolean.TRUE.equals(updated.get("updated"))) throw new IllegalStateException("Le serveur n’a pas confirmé le changement du nom.");
                    onUi(() -> { refreshConversations(); status("Nom du groupe modifié."); page.call("updateGroupName", text(updated, "displayName")); });
                } catch (Exception error) { onUi(() -> status("Modification du nom impossible : " + errorMessage(error))); }
            });
        }

        public void removeGroupMember(String conversationId,String userId) {
            run(() -> {
                try {
                    long id=Long.parseLong(conversationId), target=Long.parseLong(userId);
                    Map<String,Object> result=chat.removeGroupMember(account.token(),id,target);
                    if (!Boolean.TRUE.equals(result.get("removed")))
                        throw new IllegalStateException("Le serveur n’a pas confirmé la suppression du membre.");
                    // Fetch the updated member list in the same worker, after the removal commit.
                    // This avoids racing a second socket request against the removal request.
                    String updatedMembers = null;
                    if (target != account.userId()) {
                        updatedMembers = JSON.writeValueAsString(chat.groupMembers(account.token(),id));
                    }
                    final String membersPayload = updatedMembers;
                    onUi(() -> {
                        refreshConversations();
                        if(target==account.userId()) {
                            status("Vous avez quitté le groupe.");
                            if(selectedId==id) { selectedId=-1; page.call("clearSelectedConversation"); }
                        } else {
                            page.call("showGroupMembers",membersPayload);
                            status("Membre supprimé du groupe.");
                        }
                    });
                } catch(Exception error) {
                    onUi(() -> {
                        if (selectedId > 0 && String.valueOf(selectedId).equals(conversationId))
                            loadGroupMembers(conversationId); // Re-enable the row action after a failed request.
                        status("Suppression impossible : "+errorMessage(error));
                    });
                }
            });
        }

        private List<Long> resolveContactIds(String memberIdList) throws IOException {
            if (memberIdList == null || memberIdList.isBlank()) return List.of();
            Set<Long> allowed = new HashSet<>();
            for (Map<String,Object> friend : messenger.friends(account.token()))
                allowed.add(number(friend, "id"));
            LinkedHashSet<Long> selected = new LinkedHashSet<>();
            for (String raw : memberIdList.split("[,;\\n]+")) {
                String value = raw.trim();
                if (value.isEmpty()) continue;
                long id;
                try { id = Long.parseLong(value); }
                catch (NumberFormatException error) { throw new IllegalArgumentException("Contact sélectionné invalide."); }
                if (!allowed.contains(id)) throw new IllegalArgumentException("Un contact sélectionné ne figure plus dans votre liste de contacts.");
                if (id == account.userId()) throw new IllegalArgumentException("Vous ne pouvez pas vous ajouter vous-même.");
                selected.add(id);
            }
            if (selected.size() > 9) throw new IllegalArgumentException("Un groupe peut contenir au maximum 10 personnes, vous compris.");
            return List.copyOf(selected);
        }

        private List<Long> resolvePhoneNumbers(String phoneList) throws IOException {
            if (phoneList == null || phoneList.isBlank()) return List.of();
            LinkedHashSet<Long> ids = new LinkedHashSet<>();
            for (String raw : phoneList.split("[,;\\n]+")) {
                String phone = raw.trim();
                if (phone.isEmpty()) continue;
                String normalized = phone.replaceAll("[\\s().-]", "");
                if (!normalized.matches("\\+?[0-9]{8,15}")) throw new IllegalArgumentException("Numéro invalide : " + phone);
                List<Map<String,Object>> results = messenger.search(account.token(), normalized);
                Map<String,Object> match = results.stream().filter(row -> normalized.equals(
                        Objects.toString(row.get("phone"), "").replaceAll("[\\s().-]", ""))).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Aucun compte ChatFlow trouvé pour " + phone));
                ids.add(number(match, "id"));
            }
            if (ids.size() > 9) throw new IllegalArgumentException("Un groupe peut contenir au maximum 10 personnes, vous compris.");
            return List.copyOf(ids);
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
            boolean voice = contentType != null && contentType.startsWith("audio/")
                    && filename != null && filename.matches("message-vocal-[0-9]+\\.(wav|webm|ogg|m4a)");
            status(voice ? "Envoi du message vocal…" : "Envoi de « " + filename + " »…");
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
                                voice ? "Message vocal envoyé." : "Fichier envoyé avec succès : " + filename,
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

                    if (!mime.startsWith("image/") && !mime.startsWith("audio/") && !mime.startsWith("video/")) return;
                    String data = Objects.toString(result.get("data"), "");
                    if (mime.startsWith("audio/")) {
                        byte[] bytes = Base64.getDecoder().decode(data);
                        if (bytes.length > 12 * 1024 * 1024) throw new IOException("Fichier audio trop volumineux.");
                        String suffix = switch (mime) { case "audio/wav", "audio/x-wav" -> ".wav"; case "audio/mp4" -> ".m4a"; case "audio/ogg" -> ".ogg"; default -> ".webm"; };
                        Path temporary = createAudioPreview(bytes, suffix);
                        onUi(() -> page.call("showAudioAttachment", blobId, mime, temporary.toUri().toString()));
                        return;
                    }
                    onUi(() -> page.call(
                            mime.startsWith("audio/") ? "showAudioAttachment" : mime.startsWith("video/") ? "showVideoAttachment" : "showAttachmentPreview",
                            blobId, mime, data));
                } catch (Exception error) {
                    onUi(() -> { page.call("audioPreviewFailed", blobId); status("Aperçu indisponible : " + transferError(error)); });
                }
            });
        }

        public void releaseAudioPreview(String uri) {
            run(() -> {
                Path path = Path.of(java.net.URI.create(uri));
                if (voicePreviews.contains(path)) {
                    Files.deleteIfExists(path);
                    voicePreviews.remove(path);
                }
            });
        }

        public void previewPdf(String blobId) {
            if (closed) return;
            long id = parseLong(blobId);
            if (id <= 0) return;
            long version = selectionVersion;
            pdfPreviews.thumbnail(id).whenComplete((preview, error) -> onUi(() -> {
                if (version != selectionVersion) return;
                if (error != null) page.call("pdfPreviewFailed", blobId, PdfPreviewService.failure(error).getMessage());
                else page.call("showPdfPreview", blobId, preview.pages(), preview.pngBase64());
            }));
        }

        public void previewLocalPdf(String filename, String base64, String requestId, String message) {
            if (closed) return;
            try {
                PdfPreviewService local = PdfPreviewService.local(base64);
                if (pdfDraftDocument != null) pdfDraftDocument.close();
                pdfDraftDocument = new PdfDocumentView(page.root().getScene() == null ? null
                        : page.root().getScene().getWindow(), local, 1, filename, message,
                        text -> page.call("confirmStagedPdf", requestId, text));
                pdfDraftDocument.show();
            } catch (IOException error) {
                status(PdfPreviewService.failure(error).getMessage());
            }
        }

        public void openPdf(String blobId) {
            if (closed) return;
            long id = parseLong(blobId);
            if (id <= 0) return;
            if (pdfDocument != null) pdfDocument.close();
            pdfDocument = new PdfDocumentView(page.root().getScene() == null ? null
                    : page.root().getScene().getWindow(), pdfPreviews, id);
            pdfDocument.show();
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
                    if (error instanceof SocketClient.ServerException) pdfPreviews.invalidate(Long.parseLong(blobId));
                    onUi(() -> downloadFinished(blobId, "Téléchargement impossible : " + transferError(error)));
                }
            });
        }

        public void startCall(String type) {
            if (closed || callActionPending || activeCallId > 0 || incomingCallId > 0) return;
            callActionPending = true;
            long revision = callRevision;
            Map<String, Object> conversation = conversations.stream()
                    .filter(row -> number(row, "id") == selectedId).findFirst().orElse(null);
            boolean video = "VIDEO".equalsIgnoreCase(type);
            if (!MediaPermissionService.request(page.root().getScene() == null ? null
                    : page.root().getScene().getWindow(), video, account.userId())) {
                callActionPending = false;
                status(video ? "Autorisation de la caméra et du microphone refusée. Appel annulé."
                        : "Autorisation du microphone refusée. Appel annulé.");
                return;
            }
            if (closed || revision != callRevision) return;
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
            if (closed || callActionPending || !Long.toString(incomingCallId).equals(callId)) return;
            long id = incomingCallId;
            callActionPending = true;
            boolean video = pendingIncomingVideo;
            boolean allowed = MediaPermissionService.request(
                    page.root().getScene().getWindow(), video, account.userId());
            // A terminal socket event can arrive during the modal dialog's nested event loop.
            if (closed || incomingCallId != id) return;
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
            if (closed || callActionPending || !Long.toString(incomingCallId).equals(callId)) return;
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
            if (closed || callActionPending || activeCallId > 0 || incomingCallId > 0
                    || activeGroupCallId > 0 || selectedId <= 0) return;
            Map<String,Object> conversation = conversations.stream()
                    .filter(row -> number(row, "id") == selectedId).findFirst().orElse(null);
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
            long conversationId = selectedId;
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
            if (closed || callActionPending || activeCallId > 0) return;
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

        public void logout() {
            if (closed) return;
            signedOut.run();
        }
    }

    private void incomingGroupCall(Map<?, ?> data) {
        long id = number(data, "callId");
        if (activeGroupCallId > 0 || activeCallId > 0 || callActionPending) return;
        activeGroupCallId = id;
        activeGroupCallConversationId = number(data, "conversationId");
        activeGroupCallCreatorId = number(data, "createdBy");
        activeGroupCallType = text(data, "type");
        String groupName = conversations.stream()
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
        if (activeGroupCallId != id || closed) return;
        if (answer == join) new Actions().acceptGroupCall(Long.toString(id));
        else { new Actions().declineGroupCall(Long.toString(id)); activeGroupCallId = -1; pendingGroupSignals.clear(); }
    }

    private void openGroupCallWindow(String message) {
        groupVideoEnabled = "VIDEO".equalsIgnoreCase(activeGroupCallType);
        if (groupCallStage != null) { updateGroupCallState(message); groupCallStage.toFront(); return; }
        groupCallStateLabel = new Label(message);
        groupCallStateLabel.setWrapText(true);
        Label title = new Label("Appel " + ("VIDEO".equalsIgnoreCase(activeGroupCallType) ? "vidéo" : "audio") + " de groupe");
        title.setStyle("-fx-font-size: 23px; -fx-font-weight: 800; -fx-text-fill: #191b32;");
        groupCallParticipantsLabel = new Label("Présence dans l’appel…");
        groupCallParticipantsLabel.setStyle("-fx-background-color: #eee9ff; -fx-text-fill: #6042ce; -fx-font-size: 13px; -fx-font-weight: bold; -fx-padding: 10 16; -fx-background-radius: 18;");
        Label conversation = new Label(conversations.stream().filter(row -> number(row, "id") == activeGroupCallConversationId)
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
        leave.setOnAction(e -> new Actions().leaveGroupCall());
        Button end = new Button("Terminer pour tous");
        end.setOnAction(e -> new Actions().endGroupCall());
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
        groupCallStage.setOnCloseRequest(e -> { e.consume(); new Actions().leaveGroupCall(); });
        groupCallStage.show();
    }

    /** Build a small WebRTC mesh: one authenticated peer connection per remote participant. */
    private void startGroupMedia(Map<String, Object> call) {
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

    private void startGroupPeer(long remoteUserId) {
        cancelVoice();
        long callId = activeGroupCallId;
        if (callId <= 0 || remoteUserId <= 0 || remoteUserId == account.userId()
                || groupMediaSessions.containsKey(remoteUserId) || !groupPeersStarting.add(remoteUserId)) return;
        groupMediaStates.put(remoteUserId, "Connexion en cours");
        updateGroupCallParticipants();
        boolean video = groupVideoEnabled;
        CallSignalSender sender = new CallSignalSender(id -> !closed && activeGroupCallId == id,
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
                if (closed || activeGroupCallId != callId || groupSignalSenders.get(remoteUserId) != sender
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

    private CompletableFuture<CallMediaSession.SharedMedia> groupDevices(boolean video) {
        if (groupDevices == null) {
            // Queued on the same single-thread executor, ahead of the peers that need it.
            groupDevices = CompletableFuture.supplyAsync(() -> {
                try { voiceCapture.released().get(5, java.util.concurrent.TimeUnit.SECONDS); }
                catch (Exception error) { throw new IllegalStateException("Le microphone est encore occupé.", error); }
                return new CallMediaSession.SharedMedia(video);
            }, io);
        }
        return groupDevices;
    }

    /** Asks the server for its TURN relay; calls still work on a LAN without one. */
    private CallMediaSession.TurnServer turnServer(long callId, boolean groupCall) {
        try {
            return CallMediaSession.TurnServer.from(chat.iceConfig(account.token(), callId, groupCall));
        } catch (Exception error) {
            CALL_LOG.log(System.Logger.Level.WARNING, "No ICE configuration from server: {0}",
                    error.getClass().getSimpleName());
            return null;
        }
    }

    private void receiveGroupSignal(Map<?, ?> data) {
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

    private void closeGroupPeer(long userId) {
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

    private void toggleGroupMicrophone() {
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

    private void updateGroupMicrophoneButton() {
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

    private void toggleGroupCamera() {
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

    private void chooseGroupCamera() {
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

    private void chooseCallCamera() {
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

    private Optional<VideoDevice> chooseCamera(List<VideoDevice> cameras, VideoDevice selected, Window owner) {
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

    private void updateGroupCallState(String message) {
        if (groupCallStateLabel != null) groupCallStateLabel.setText(message);
    }

    private static String groupMediaLabel(String state) {
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "NEW", "CONNECTING" -> "Connexion en cours";
            case "CONNECTED" -> "Connecté";
            case "DISCONNECTED", "CLOSED" -> "Déconnecté";
            case "FAILED" -> "Échec de connexion";
            default -> "État inconnu";
        };
    }

    private static Map<?, ?> groupCallData(Map<?, ?> data) {
        return data.get("call") instanceof Map<?, ?> call ? call : data;
    }

    private void loadGroupParticipantNames() {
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

    private void updateGroupCallParticipants() {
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

    private void finishGroupCall(String message) {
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
        if (!closed) status(message);
    }

    private void incomingCall(Map<?, ?> data) {
        long callId = number(data, "callId");
        String type = text(data, "type");
        if (incomingCallId == callId || activeCallId > 0 || callActionPending) return;
        incomingCallId = callId;
        pendingCallSignals.expectIncoming(callId);
        callPeerName = conversations.stream().filter(row -> number(row, "otherId") == number(data, "callerId"))
                .map(row -> text(row, "displayName")).filter(name -> !name.isBlank())
                .findFirst().orElse("Votre interlocuteur");
        pendingIncomingVideo = "VIDEO".equals(type);
        String label = pendingIncomingVideo ? "appel vidéo" : "appel audio";
        page.call("incomingCall", Long.toString(callId), label, callPeerName);
    }

    private void callAccepted(Map<?, ?> data) {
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

    private void startMedia(long callId, boolean video, boolean polite) {
        cancelVoice();
        if (mediaSession != null || mediaStarting || activeCallId != callId) return;
        mediaStarting = true;
        long revision = callRevision;
        // Device initialization may block while the OS opens the microphone/camera.
        // Keep it off the JavaFX Application Thread.
        io.submit(() -> {
            CallMediaSession created;
            try {
                voiceCapture.released().get(5, java.util.concurrent.TimeUnit.SECONDS);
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
                if (closed || activeCallId != callId || revision != callRevision) {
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

    private void receiveCallSignal(Map<?, ?> data) {
        long id = number(data, "callId");
        String payload = text(data, "payload");
        if (id == activeCallId && mediaSession != null) mediaSession.receive(payload);
        else {
            boolean buffered = pendingCallSignals.offer(id, payload);
            CALL_LOG.log(System.Logger.Level.INFO, "call={0} signal {1} before media ready; buffered={2}",
                    id, text(data, "signalType"), buffered);
        }
    }

    private void openCallWindow(boolean video, String initialStatus) {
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
            if (!closed) new Actions().endCall();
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
            if (activeCallId > 0 && !closed) new Actions().endCall();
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
    private void startCallTimer() {
        if (callTimer != null || callDurationLabel == null) return;
        long connectedAt = System.nanoTime();
        callDurationLabel.setText(formatDuration(0));
        callTimer = new Timeline(new KeyFrame(Duration.millis(500), event ->
                callDurationLabel.setText(formatDuration((System.nanoTime() - connectedAt) / 1_000_000_000L))));
        callTimer.setCycleCount(Timeline.INDEFINITE);
        callTimer.play();
    }

    private void stopCallTimer() {
        if (callTimer != null) callTimer.stop();
        callTimer = null;
        callDurationLabel = null;
    }

    private static String formatDuration(long seconds) {
        return seconds < 3600
                ? String.format("%02d:%02d", seconds / 60, seconds % 60)
                : String.format("%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60);
    }

    private void finishCall(String message) {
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
        if (!closed) status(message);
    }

    private static String initials(String name) {
        return java.util.Arrays.stream(name.trim().split("\\s+"))
                .limit(2).filter(word -> !word.isEmpty())
                .map(word -> word.substring(0, word.offsetByCodePoints(0, 1)))
                .collect(java.util.stream.Collectors.joining()).toUpperCase(Locale.ROOT);
    }

    private static String mediaState(String state) {
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "NEW", "CONNECTING" -> "Connexion à l’appel…";
            case "CONNECTED" -> "Appel connecté";
            case "DISCONNECTED" -> "Connexion interrompue · Reconnexion…";
            case "FAILED" -> "Erreur de connexion · Vous pouvez raccrocher et réessayer";
            case "CLOSED" -> "Appel terminé";
            default -> "État de connexion : " + state;
        };
    }

    private void callRequest(Request request) {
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
            downloadFinished(blobId, "Téléchargement annulé.", "info");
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
                        downloadFinished(blobId, "Enregistrement annulé.", "info");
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
                        "Fichier enregistré : " + target.getFileName(), "success"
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
        downloadFinished(blobId, message, "error");
    }

    private void downloadFinished(String blobId, String message, String type) {
        page.call("attachmentDownloadFinished", blobId, message, type);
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
        if (activeGroupCallId > 0) finishGroupCall("Session fermée.");
        closed = true;
        pdfPreviews.close();
        if (pdfDraftDocument != null) { pdfDraftDocument.close(); pdfDraftDocument = null; }
        if (pdfDocument != null) { pdfDocument.close(); pdfDocument = null; }
        voiceCapture.close();
        voiceClip = null; voiceConversation = null; voiceRevision++;
        pendingCallSignals.clear();
        callSignalSender.close();
        presenceRefresh.stop();
        stopCallTimer();
        page.call("stopVoicePlayback");
        page.detach();
        CallMediaSession closingMedia = mediaSession;
        mediaSession = null;
        if (callStage != null) { callStage.setOnCloseRequest(null); callStage.close(); callStage = null; }
        SocketClient.EventConnection connection = events;
        events = null;
        return () -> {
            for (Path path : voicePreviews) {
                try { Files.deleteIfExists(path); } catch (IOException error) { path.toFile().deleteOnExit(); }
            }
            voicePreviews.clear();
            if (connection != null) connection.close();
            if (closingMedia != null) { try { closingMedia.close(); } catch (Exception ignored) { } }
        };
    }

    private Path createAudioPreview(byte[] bytes, String suffix) throws IOException {
        if (closed) throw new IOException("Client fermé.");
        Path temporary = Files.createTempFile("chatflow-voice-", suffix);
        voicePreviews.add(temporary);
        try {
            Files.write(temporary, bytes);
            if (closed) throw new IOException("Client fermé.");
            return temporary;
        } catch (IOException error) {
            Files.deleteIfExists(temporary); voicePreviews.remove(temporary); throw error;
        }
    }

    private void releaseVoiceDraft() {
        if (voiceDraftPreview != null) {
            new Actions().releaseAudioPreview(voiceDraftPreview.toUri().toString());
            voiceDraftPreview = null;
        }
    }

    private void cancelVoice() {
        releaseVoiceDraft();
        voiceRevision++; voiceCapture.cancel(); voiceClip = null; voiceConversation = null;
        if (!closed) page.call("voiceRecordingCancelled");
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

    private static String throwableMessage(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error instanceof Exception exception ? errorMessage(exception) : error.getClass().getSimpleName();
    }

    private static String text(Map<?, ?> row, String key) {
        return Objects.toString(row.get(key), "");
    }

    private static long number(Map<?, ?> row, String key) {
        return row.get(key) instanceof Number value
                ? value.longValue()
                : -1;
    }

    private static long parseLong(Object value) {
        try { return Long.parseLong(Objects.toString(value, "")); }
        catch (NumberFormatException ignored) { return -1; }
    }

    @FunctionalInterface
    private interface Request {
        void execute() throws IOException;
    }
}
