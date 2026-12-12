package com.chaflow.server.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.util.List;

public class PieceJointeDAO {

    public List<Map<String, Object>> findByMessageId(
            Connection cn, long messageId, long userId
    ) throws SQLException {
        String sql = """
                SELECT b.id,b.key,b.filename,b.content_type,b.byte_size,b.checksum
                FROM chatflow.active_storage_blobs b
                JOIN chatflow.active_storage_attachments a ON a.blob_id=b.id
                JOIN chatflow.message m ON m.id_message=a.record_id
                JOIN chatflow.participant pm ON pm.id_conversation=m.id_conversation
                WHERE m.id_message=? AND a.record_type='Message'
                  AND pm.id_utilisateur=? AND pm.date_sortie IS NULL
                ORDER BY b.id,a.id
                """;
        List<Map<String, Object>> blobs = new ArrayList<>();
        try (PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setLong(1, messageId);
            ps.setLong(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    blobs.add(Map.<String, Object>of(
                            "id", rs.getLong("id"),
                            "key", rs.getString("key"),
                            "filename", rs.getString("filename"),
                            "contentType", rs.getString("content_type"),
                            "byteSize", rs.getLong("byte_size"),
                            "checksum", rs.getString("checksum")
                    ));
                }
            }
        }
        return blobs;
    }

    public Optional<Map<String, Object>> findById(
            Connection cn, long blobId, long userId
    ) throws SQLException {
        String sql = """
                SELECT b.id,b.key,b.filename,b.content_type,b.byte_size,b.checksum
                FROM chatflow.active_storage_blobs b
                JOIN chatflow.active_storage_attachments a ON a.blob_id=b.id
                JOIN chatflow.message m ON m.id_message=a.record_id
                JOIN chatflow.participant pm ON pm.id_conversation=m.id_conversation
                WHERE b.id=? AND a.record_type='Message' AND pm.id_utilisateur=? AND pm.date_sortie IS NULL
                LIMIT 1
                """;

        try (PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setLong(1, blobId);
            ps.setLong(2, userId);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }

                return Optional.of(Map.<String, Object>of(
                        "id", rs.getLong("id"),
                        "key", rs.getString("key"),
                        "filename", rs.getString("filename"),
                        "contentType", rs.getString("content_type"),
                        "byteSize", rs.getLong("byte_size"),
                        "checksum", rs.getString("checksum")
                ));
            }
        }
    }

    public long insertBlob(
            Connection cn,
            String key,
            String filename,
            String contentType,
            long byteSize,
            String checksum
    ) throws SQLException {

        String sql = """
                INSERT INTO chatflow.active_storage_blobs
                    (key, filename, content_type, byte_size, checksum)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id
                """;

        try (PreparedStatement ps = cn.prepareStatement(sql)) {
            ps.setString(1, key);
            ps.setString(2, filename);
            ps.setString(3, contentType);
            ps.setLong(4, byteSize);
            ps.setString(5, checksum);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException(
                            "Insertion du fichier sans identifiant retourné."
                    );
                }

                return rs.getLong("id");
            }
        }
    }
}
