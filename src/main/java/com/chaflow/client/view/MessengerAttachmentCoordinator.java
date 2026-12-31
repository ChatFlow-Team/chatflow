package com.chaflow.client.view;

import com.chaflow.client.SocketClient;
import com.chaflow.client.service.MediaPermissionService;
import com.chaflow.client.service.PdfPreviewService;
import com.chaflow.client.service.VoiceRecordingService;
import com.chaflow.shared.AttachmentFiles;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.stage.FileChooser;
import javafx.stage.Window;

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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class MessengerAttachmentCoordinator {
    private final MessengerView view;
    private final PdfPreviewService pdfPreviews;
    private final VoiceRecordingService voiceCapture = new VoiceRecordingService();
    private final Set<Path> voicePreviews = ConcurrentHashMap.newKeySet();
    private PdfDocumentView pdfDocument;
    private PdfDocumentView pdfDraftDocument;
    private VoiceRecordingService.Clip voiceClip;
    private Path voiceDraftPreview;
    private String voiceConversation;
    private long voiceRevision;

    MessengerAttachmentCoordinator(MessengerView view) {
        this.view = view;
        pdfPreviews = new PdfPreviewService(
                id -> view.chat().downloadAttachment(view.account().token(), id));
    }

    VoiceRecordingService voiceCapture() {
        return voiceCapture;
    }

    void startVoiceRecording(String conversationId) {
        if (view.isClosed() || view.selectedConversationId() <= 0
                || !Long.toString(view.selectedConversationId()).equals(conversationId)) {
            throw new IllegalStateException("Sélectionnez une conversation.");
        }
        if (view.microphoneReserved()) throw new IllegalStateException("Microphone réservé à l’appel.");
        if (voiceConversation != null) throw new IllegalStateException("Terminez le message vocal actuel.");
        if (!MediaPermissionService.request(view.page().root().getScene().getWindow(),
                false, view.account().userId())) {
            throw new IllegalStateException("Autorisation du microphone refusée.");
        }
        if (view.isClosed() || view.callActionOrCallActive())
            throw new IllegalStateException("Microphone réservé à l’appel.");
        long revision = ++voiceRevision;
        voiceConversation = conversationId;
        try {
            voiceCapture.start(() -> view.onUi(() -> {
                if (voiceRevision == revision) view.page().call("voiceRecordingStarted");
            })).thenApply(clip -> {
                try {
                    return Map.entry(clip, createAudioPreview(clip.wav(), ".wav"));
                } catch (IOException error) {
                    throw new java.util.concurrent.CompletionException(error);
                }
            }).whenComplete((preview, error) -> view.onUi(() -> {
                if (voiceRevision != revision) {
                    if (preview != null) releaseAudioPreview(preview.getValue().toUri().toString());
                    return;
                }
                if (error != null) {
                    voiceConversation = null;
                    view.page().call("nativeVoiceRecordingFailed",
                            "Enregistrement impossible. Vérifiez le microphone et ses permissions.");
                } else {
                    voiceClip = preview.getKey();
                    voiceDraftPreview = preview.getValue();
                    view.page().call("voiceRecordingReady",
                            voiceClip.seconds(), voiceDraftPreview.toUri().toString());
                }
            }));
        } catch (RuntimeException error) {
            voiceConversation = null;
            throw error;
        }
    }

    void stopVoiceRecording() {
        voiceCapture.stop();
    }

    void cancelVoiceRecording() {
        cancelVoice();
    }

    void sendVoiceRecording() {
        if (voiceClip == null || voiceConversation == null) return;
        VoiceRecordingService.Clip clip = voiceClip;
        String conversation = voiceConversation;
        voiceClip = null;
        voiceConversation = null;
        releaseVoiceDraft();
        view.run(() -> {
            String encoded = Base64.getEncoder().encodeToString(clip.wav());
            view.onUi(() -> {
                view.page().call("nativeVoiceRecordingSending");
                upload(conversation, "message-vocal-" + System.currentTimeMillis() + ".wav",
                        "audio/wav", encoded);
            });
        });
    }

    void upload(String conversationId, String filename, String contentType, String base64Data) {
        boolean voice = contentType != null && contentType.startsWith("audio/")
                && filename != null && filename.matches("message-vocal-[0-9]+\\.(wav|webm|ogg|m4a)");
        view.status(voice ? "Envoi du message vocal…" : "Envoi de « " + filename + " »…");
        view.run(() -> {
            try {
                long id = Long.parseLong(conversationId);
                if (id <= 0) throw new IllegalArgumentException("Sélectionnez une conversation.");
                if (base64Data == null || base64Data.length() > 16_777_216) {
                    throw new IllegalArgumentException("Fichier trop volumineux (maximum 12 Mo).");
                }
                view.chat().uploadAttachment(view.account().token(), id, filename, contentType, base64Data);
                view.onUi(() -> {
                    view.page().call("attachmentFinished",
                            voice ? "Message vocal envoyé." : "Fichier envoyé avec succès : " + filename, true);
                    if (view.selectedConversationId() == id) view.loadHistory();
                    else view.refreshConversations();
                });
            } catch (Exception error) {
                String prefix = error instanceof IOException
                        && !(error instanceof SocketClient.ServerException)
                        ? "Envoi non confirmé. Vérifiez l’historique avant de réessayer. "
                        : "Envoi refusé : ";
                String message = prefix + transferError(error);
                view.onUi(() -> view.page().call("attachmentFinished", message, false));
            }
        });
    }

    void previewAttachment(String blobId) {
        view.run(() -> {
            try {
                Map<String, Object> result = view.chat().downloadAttachment(
                        view.account().token(), Long.parseLong(blobId));
                String mime = Objects.toString(result.get("contentType"), "application/octet-stream");
                if (!mime.startsWith("image/") && !mime.startsWith("audio/")
                        && !mime.startsWith("video/")) return;
                String data = Objects.toString(result.get("data"), "");
                if (mime.startsWith("audio/")) {
                    byte[] bytes = Base64.getDecoder().decode(data);
                    if (bytes.length > 12 * 1024 * 1024) throw new IOException("Fichier audio trop volumineux.");
                    String suffix = switch (mime) {
                        case "audio/wav", "audio/x-wav" -> ".wav";
                        case "audio/mp4" -> ".m4a";
                        case "audio/ogg" -> ".ogg";
                        default -> ".webm";
                    };
                    Path temporary = createAudioPreview(bytes, suffix);
                    view.onUi(() -> view.page().call(
                            "showAudioAttachment", blobId, mime, temporary.toUri().toString()));
                    return;
                }
                String function = mime.startsWith("video/")
                        ? "showVideoAttachment" : "showAttachmentPreview";
                view.onUi(() -> view.page().call(function, blobId, mime, data));
            } catch (Exception error) {
                view.onUi(() -> {
                    view.page().call("audioPreviewFailed", blobId);
                    view.status("Aperçu indisponible : " + transferError(error));
                });
            }
        });
    }

    void releaseAudioPreview(String uri) {
        view.run(() -> {
            Path path = Path.of(java.net.URI.create(uri));
            if (voicePreviews.contains(path)) {
                Files.deleteIfExists(path);
                voicePreviews.remove(path);
            }
        });
    }

    void previewPdf(String blobId) {
        if (view.isClosed()) return;
        long id = MessengerView.parseLong(blobId);
        if (id <= 0) return;
        long version = view.selectionVersion();
        pdfPreviews.thumbnail(id).whenComplete((preview, error) -> view.onUi(() -> {
            if (!view.isSelectionVersion(version)) return;
            if (error != null) {
                view.page().call("pdfPreviewFailed", blobId, PdfPreviewService.failure(error).getMessage());
            } else {
                view.page().call("showPdfPreview", blobId, preview.pages(), preview.pngBase64());
            }
        }));
    }

    void previewLocalPdf(String filename, String base64, String requestId, String message) {
        if (view.isClosed()) return;
        try {
            PdfPreviewService local = PdfPreviewService.local(base64);
            if (pdfDraftDocument != null) pdfDraftDocument.close();
            pdfDraftDocument = new PdfDocumentView(ownerWindow(), local, 1, filename, message,
                    text -> view.page().call("confirmStagedPdf", requestId, text));
            pdfDraftDocument.show();
        } catch (IOException error) {
            view.status(PdfPreviewService.failure(error).getMessage());
        }
    }

    void openPdf(String blobId) {
        if (view.isClosed()) return;
        long id = MessengerView.parseLong(blobId);
        if (id <= 0) return;
        if (pdfDocument != null) pdfDocument.close();
        pdfDocument = new PdfDocumentView(ownerWindow(), pdfPreviews, id);
        pdfDocument.show();
    }

    void downloadAttachment(String blobId) {
        view.status("Téléchargement de la pièce jointe…");
        view.run(() -> {
            try {
                Map<String, Object> result = view.chat().downloadAttachment(
                        view.account().token(), Long.parseLong(blobId));
                byte[] bytes = Base64.getDecoder().decode(Objects.toString(result.get("data"), ""));
                String filename = Path.of(Objects.toString(result.get("filename"), "fichier")
                        .replace('\\', '/')).getFileName().toString();
                view.onUi(() -> {
                    try {
                        chooseDownload(blobId, filename, bytes);
                    } catch (RuntimeException error) {
                        downloadFinished(blobId,
                                "Impossible d’ouvrir la fenêtre d’enregistrement. Réessayez.");
                    }
                });
            } catch (Exception error) {
                if (error instanceof SocketClient.ServerException) {
                    pdfPreviews.invalidate(Long.parseLong(blobId));
                }
                view.onUi(() -> downloadFinished(
                        blobId, "Téléchargement impossible : " + transferError(error)));
            }
        });
    }

    void cancelThumbnails() {
        pdfPreviews.cancelThumbnails();
    }

    void invalidateAll() {
        pdfPreviews.invalidateAll();
    }

    void close() {
        pdfPreviews.close();
        if (pdfDraftDocument != null) {
            pdfDraftDocument.close();
            pdfDraftDocument = null;
        }
        if (pdfDocument != null) {
            pdfDocument.close();
            pdfDocument = null;
        }
        voiceCapture.close();
        voiceClip = null;
        voiceConversation = null;
        voiceRevision++;
    }

    void stopVoicePlayback() {
        view.page().call("stopVoicePlayback");
    }

    void deleteTemporaryFiles() {
        for (Path path : voicePreviews) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException error) {
                path.toFile().deleteOnExit();
            }
        }
        voicePreviews.clear();
    }

    private Path createAudioPreview(byte[] bytes, String suffix) throws IOException {
        if (view.isClosed()) throw new IOException("Client fermé.");
        Path temporary = Files.createTempFile("chatflow-voice-", suffix);
        voicePreviews.add(temporary);
        try {
            Files.write(temporary, bytes);
            if (view.isClosed()) throw new IOException("Client fermé.");
            return temporary;
        } catch (IOException error) {
            Files.deleteIfExists(temporary);
            voicePreviews.remove(temporary);
            throw error;
        }
    }

    private void releaseVoiceDraft() {
        if (voiceDraftPreview != null) {
            releaseAudioPreview(voiceDraftPreview.toUri().toString());
            voiceDraftPreview = null;
        }
    }

    private void cancelVoice() {
        releaseVoiceDraft();
        voiceRevision++;
        voiceCapture.cancel();
        voiceClip = null;
        voiceConversation = null;
        if (!view.isClosed()) view.page().call("voiceRecordingCancelled");
    }

    private Window ownerWindow() {
        return view.page().root().getScene() == null ? null : view.page().root().getScene().getWindow();
    }

    private void chooseDownload(String blobId, String filename, byte[] bytes) {
        int dot = filename.lastIndexOf('.');
        String extension = dot > 0 && dot < filename.length() - 1 ? filename.substring(dot) : "";
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Enregistrer la pièce jointe");
        chooser.setInitialFileName(filename);
        if (!extension.isEmpty()) {
            chooser.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("Fichiers " + extension, "*" + extension));
        }
        java.io.File destination = chooser.showSaveDialog(ownerWindow());
        if (destination == null) {
            downloadFinished(blobId, "Téléchargement annulé.", "info");
            return;
        }
        Path target = !extension.isEmpty()
                && !destination.getName().toLowerCase(Locale.ROOT).endsWith(extension.toLowerCase(Locale.ROOT))
                ? destination.toPath().resolveSibling(destination.getName() + extension)
                : destination.toPath();
        view.run(() -> {
            boolean exists = Files.exists(target);
            view.onUi(() -> {
                if (exists) {
                    Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION,
                            "Le fichier « " + target.getFileName() + " » existe déjà. Le remplacer ?",
                            ButtonType.YES, ButtonType.CANCEL);
                    confirmation.setTitle("Confirmer le remplacement");
                    confirmation.setHeaderText(null);
                    if (ownerWindow() != null) confirmation.initOwner(ownerWindow());
                    if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.YES) {
                        downloadFinished(blobId, "Enregistrement annulé.", "info");
                        return;
                    }
                }
                saveDownload(blobId, target, bytes, exists);
            });
        });
    }

    private void saveDownload(String blobId, Path target, byte[] bytes, boolean replace) {
        view.run(() -> {
            try {
                AttachmentFiles.save(target, bytes, replace);
                view.onUi(() -> downloadFinished(
                        blobId, "Fichier enregistré : " + target.getFileName(), "success"));
            } catch (Exception error) {
                error.printStackTrace();
                String cleanup = error.getSuppressed().length > 0
                        ? " Un fichier temporaire n’a pas pu être nettoyé dans le dossier choisi." : "";
                view.onUi(() -> downloadFinished(blobId, localFileError(error) + cleanup));
            }
        });
    }

    private void downloadFinished(String blobId, String message) {
        downloadFinished(blobId, message, "error");
    }

    private void downloadFinished(String blobId, String message, String type) {
        view.page().call("attachmentDownloadFinished", blobId, message, type);
    }

    private static String transferError(Exception error) {
        if (error instanceof java.net.SocketTimeoutException) return "Le serveur ne répond pas dans le délai prévu.";
        if (error instanceof java.net.ConnectException) return "Impossible de joindre le serveur.";
        if (error instanceof java.net.SocketException) return "La connexion a été interrompue.";
        if ("Server closed the connection.".equals(error.getMessage())) return "Le serveur a fermé la connexion.";
        return MessengerView.errorMessage(error);
    }

    private static String localFileError(Exception error) {
        if (error instanceof AccessDeniedException || error instanceof SecurityException)
            return "Enregistrement impossible : accès refusé au dossier choisi.";
        if (error instanceof NoSuchFileException)
            return "Enregistrement impossible : le dossier choisi est introuvable.";
        if (error instanceof FileAlreadyExistsException)
            return "Le fichier existe déjà. Choisissez un autre nom ou confirmez son remplacement.";
        if (error instanceof AtomicMoveNotSupportedException)
            return "Remplacement impossible sur ce support. Choisissez un autre dossier.";
        return "Enregistrement impossible. Vérifiez les droits et l’espace disque du dossier choisi.";
    }
}
