package com.chaflow.server.storage;

import javax.sql.DataSource;
import com.chaflow.shared.AttachmentFiles;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import com.chaflow.server.dao.PieceJointeDAO;

/**
 * Stores attachment bytes on disk and their metadata in PostgreSQL.
 * The client-provided filename is metadata only; the physical path always uses
 * a server-generated key.
 */
public final class StorageService {
    public static final long MAX_FILE_SIZE = 12L * 1024 * 1024;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "pdf", "doc", "docx", "txt", "webm", "ogg", "wav", "m4a", "mp4", "mov"
    );
    private final PieceJointeDAO pieceJointeDAO = new PieceJointeDAO();
    private final DataSource dataSource;
    private final Path root;

    public StorageService(DataSource dataSource) {
        this(dataSource, Paths.get(System.getenv().getOrDefault("CHAFLOW_STORAGE_ROOT", "storage")));
    }

    public StorageService(DataSource dataSource, Path root) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.root = Objects.requireNonNull(root).toAbsolutePath().normalize();
    }
//chaimae Utilisation de Map<String, Object> au lieu d'un modèle Java dédié.
 public Map<String,Object> upload(long userId, long conversationId, String filename,
                                     String contentType, byte[] bytes) throws Exception {
        if (userId <= 0 || conversationId <= 0) throw new IllegalArgumentException("Conversation invalide.");
        if (filename == null || filename.isBlank() || filename.length() > 255)
            throw new IllegalArgumentException("Nom de fichier invalide.");
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_SIZE)
            throw new IllegalArgumentException("Le fichier doit contenir de 1 octet à 12 Mo.");

        String safeName = Paths.get(filename.replace('\\', '/')).getFileName().toString();
        if (safeName.isBlank() || safeName.contains("..")) throw new IllegalArgumentException("Nom de fichier invalide.");
        String extension = extensionOf(safeName);
        if (!ALLOWED_EXTENSIONS.contains(extension))
            throw new IllegalArgumentException("Type de fichier refusé. Formats acceptés : images, PDF, DOC, DOCX et TXT.");

        String detectedMime = detectMime(extension, bytes);
        String suppliedMime = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT).trim();
        // WebM is a container for both voice notes and video messages. Preserve the
        // authenticated sender's declared media class after validating the EBML signature.
        if ("webm".equals(extension) && suppliedMime.startsWith("audio/")) detectedMime = "audio/webm";
        if (!suppliedMime.isEmpty() && !suppliedMime.equals("application/octet-stream")
                && !mimeCompatible(extension, suppliedMime, detectedMime)) {
            throw new IllegalArgumentException("Le contenu du fichier ne correspond pas à son type déclaré.");
        }

        String key = UUID.randomUUID().toString().replace("-", "");
        Path target = pathFor(key);
        boolean committed = false;
        boolean created = false;
        Throwable failure = null;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                requireMember(c, userId, conversationId);
                Files.createDirectories(target.getParent());
                try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                    created = true;
                    output.write(bytes);
                }

                // SCRUM-122 - Diyae Fanoui : insertion des métadonnées de la pièce jointe.
                long blobId = pieceJointeDAO.insertBlob(
                        c,
                        key,
                        safeName,
                        detectedMime,
                        bytes.length,
                        sha256(bytes)
                );
                long messageId;
                String sentAt;
                String messageType = detectedMime.startsWith("image/") ? "IMAGE" : detectedMime.startsWith("audio/") ? "AUDIO" : detectedMime.startsWith("video/") ? "VIDEO" : "FICHIER";
                try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO chatflow.message(id_conversation,id_expediteur,contenu,type_message)
                    VALUES(?,?,?,?) RETURNING id_message,envoye_le
                    """)) {
                    p.setLong(1,conversationId); p.setLong(2,userId); p.setString(3,safeName); p.setString(4,messageType);
                    try (ResultSet r=p.executeQuery()) { r.next(); messageId=r.getLong(1); sentAt=r.getTimestamp(2).toInstant().toString(); }
                }
                // SCRUM-122 - Diyae Fanoui : association de la pièce jointe au message.
                try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO chatflow.active_storage_attachments(name,record_type,record_id,blob_id)
                    VALUES('file','Message',?,?)
                    """)) { p.setLong(1,messageId); p.setLong(2,blobId); p.executeUpdate(); }
                try (PreparedStatement p = c.prepareStatement("""
                    INSERT INTO chatflow.message_destinataire(id_message,id_destinataire)
                    SELECT ?,id_utilisateur FROM chatflow.participant
                    WHERE id_conversation=? AND id_utilisateur<>? AND date_sortie IS NULL
                    """)) { p.setLong(1,messageId); p.setLong(2,conversationId); p.setLong(3,userId); p.executeUpdate(); }
                try (PreparedStatement p = c.prepareStatement("UPDATE chatflow.conversation SET derniere_activite=CURRENT_TIMESTAMP WHERE id_conversation=?")) {
                    p.setLong(1,conversationId); p.executeUpdate();
                }
                c.commit(); committed=true;
                //chaimae Les données de la pièce jointe sont représentées par une Map
                Map<String,Object> out = new LinkedHashMap<>();
                               out.put("id",messageId); out.put("senderId",userId); out.put("content",safeName);
                out.put("sentAt",sentAt); out.put("type",messageType); out.put("attachment",Map.of(
                        "id",blobId,"filename",safeName,"contentType",detectedMime,"byteSize",bytes.length));
                return out;
                // SCRUM-122 - Diyae Fanoui : rollback de la transaction et propagation des erreurs.
            } catch (Exception e) {
                try {
                    c.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        } catch (Exception | Error error) {
            failure = error;
            throw error;
        } finally {
            if (!committed && created) AttachmentFiles.deleteIncomplete(target, failure);
        }
    }
    //chaimae Les données retournées lors du téléchargement sont également représentées par une Map.

    public Map<String,Object> download(long userId, long blobId) throws Exception {
        String key, filename, mime, checksum;
        long expectedSize;
        // SCRUM-122 - Diyae Fanoui : recherche des métadonnées par blobId avec contrôle d'accès.
        try (Connection c=dataSource.getConnection()) {
            Map<String, Object> blob = pieceJointeDAO
                    .findById(c, blobId, userId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Pièce jointe introuvable ou accès non autorisé."
                    ));
            key = (String) blob.get("key");
            filename = (String) blob.get("filename");
            mime = (String) blob.get("contentType");
            expectedSize = (Long) blob.get("byteSize");
            checksum = (String) blob.get("checksum");
        }
        Path stored = pathFor(key);
        byte[] data;
        try {
            data = Files.readAllBytes(stored);
        } catch (NoSuchFileException e) {
            throw new AttachmentException("Le fichier demandé est introuvable sur le serveur.", e);
        } catch (AccessDeniedException e) {
            throw new AttachmentException("Le serveur ne peut pas lire ce fichier : accès refusé.", e);
        }
        if (data.length != expectedSize || !MessageDigest.isEqual(
                checksum.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                sha256(data).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            throw new AttachmentException("Ce fichier est incomplet ou endommagé. Téléchargement refusé.", null);
        }
        return Map.of("id",blobId,"filename",filename,"contentType",mime,
                "data",Base64.getEncoder().encodeToString(data));
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot == filename.length() - 1) return "";
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String detectMime(String ext, byte[] b) {
        boolean valid = switch (ext) {
            case "png" -> starts(b, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a);
            case "jpg", "jpeg" -> starts(b, 0xff, 0xd8, 0xff);
            case "gif" -> ascii(b, "GIF87a") || ascii(b, "GIF89a");
            case "webp" -> b.length >= 12 && ascii(b, "RIFF") && asciiAt(b, 8, "WEBP");
            case "pdf" -> ascii(b, "%PDF-");
            case "doc" -> starts(b, 0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1);
            case "docx" -> isDocxPackage(b);
            case "txt" -> isUtf8Text(b);
            case "webm" -> starts(b, 0x1a, 0x45, 0xdf, 0xa3);
            case "ogg" -> ascii(b, "OggS");
            case "wav" -> b.length >= 12 && ascii(b, "RIFF") && asciiAt(b, 8, "WAVE");
            case "m4a", "mp4", "mov" -> b.length >= 12 && asciiAt(b, 4, "ftyp");
            default -> false;
        };
        if (!valid) throw new IllegalArgumentException("Le contenu du fichier est invalide pour l’extension ." + ext + ".");
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "txt" -> "text/plain";
            case "webm" -> "video/webm";
            case "ogg" -> "audio/ogg";
            case "wav" -> "audio/wav";
            case "m4a" -> "audio/mp4";
            case "mp4" -> "video/mp4";
            case "mov" -> "video/quicktime";
            default -> "application/octet-stream";
        };
    }

    private static boolean mimeCompatible(String ext, String supplied, String detected) {
        if (supplied.equals(detected)) return true;
        return switch (ext) {
            case "jpg", "jpeg" -> supplied.equals("image/jpg") || supplied.equals("image/jpeg");
            case "doc" -> supplied.equals("application/msword") || supplied.equals("application/octet-stream");
            case "docx" -> supplied.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    || supplied.equals("application/zip") || supplied.equals("application/octet-stream");
            case "txt" -> supplied.equals("text/plain");
            case "webm" -> supplied.equals("audio/webm") || supplied.equals("audio/webm;codecs=opus") || supplied.startsWith("video/webm");
            case "ogg" -> supplied.equals("audio/ogg") || supplied.equals("audio/ogg;codecs=opus");
            case "wav" -> supplied.equals("audio/wav") || supplied.equals("audio/x-wav");
            case "m4a" -> supplied.equals("audio/mp4") || supplied.equals("audio/x-m4a");
            case "mp4" -> supplied.equals("video/mp4");
            case "mov" -> supplied.equals("video/quicktime") || supplied.equals("video/mov");
            default -> false;
        };
    }

    private static boolean isDocxPackage(byte[] data) {
        if (!starts(data, 0x50, 0x4b, 0x03, 0x04)) return false;
        boolean contentTypes = false;
        boolean document = false;
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("[Content_Types].xml".equals(entry.getName())) contentTypes = true;
                if ("word/document.xml".equals(entry.getName())) document = true;
                if (contentTypes && document) return true;
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private static boolean starts(byte[] data, int... signature) {
        if (data.length < signature.length) return false;
        for (int i=0;i<signature.length;i++) if ((data[i] & 0xff) != signature[i]) return false;
        return true;
    }
    private static boolean ascii(byte[] data, String value) { return asciiAt(data, 0, value); }
    private static boolean asciiAt(byte[] data, int offset, String value) {
        if (data.length < offset + value.length()) return false;
        for (int i=0;i<value.length();i++) if (data[offset+i] != (byte)value.charAt(i)) return false;
        return true;
    }
    private static boolean isUtf8Text(byte[] data) {
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            String value = decoder.decode(ByteBuffer.wrap(data)).toString();
            return value.chars().noneMatch(ch -> ch == 0 || (Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t'));
        } catch (CharacterCodingException e) { return false; }
    }

    private Path pathFor(String key) {
        if (key == null || !key.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Les informations de stockage de ce fichier sont invalides.");
        Path path=root.resolve(key.substring(0,2)).resolve(key.substring(2,4)).resolve(key).normalize();
        if(!path.startsWith(root)) throw new IllegalArgumentException("Le chemin de stockage de ce fichier est invalide.");
        return path;
    }
    private static void requireMember(Connection c,long user,long conversation)throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM chatflow.participant WHERE id_utilisateur=? AND id_conversation=? AND date_sortie IS NULL")) {
            p.setLong(1,user); p.setLong(2,conversation);
            try(ResultSet r=p.executeQuery()) { if(!r.next()) throw new IllegalArgumentException("Vous n’êtes pas autorisé à envoyer un fichier dans cette conversation."); }
        }
    }
    private static String sha256(byte[] bytes)throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
