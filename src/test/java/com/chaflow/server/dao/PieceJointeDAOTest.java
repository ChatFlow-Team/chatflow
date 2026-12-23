package com.chaflow.server.dao;

import com.chaflow.server.storage.StorageService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;

class PieceJointeDAOTest {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("scrum122_test")
            .withUsername("scrum122_test").withPassword("test-only");
    private static PGSimpleDataSource dataSource;
    private final PieceJointeDAO dao = new PieceJointeDAO();
    @TempDir Path storage;

    @BeforeAll static void startPostgres() {
        POSTGRES.start();
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).schemas("chatflow").defaultSchema("chatflow")
                .locations("classpath:db/migration").load().migrate();
    }

    @AfterAll static void stopPostgres() { POSTGRES.stop(); }

    @BeforeEach void fixtures() throws SQLException {
        try (Connection cn = dataSource.getConnection(); Statement s = cn.createStatement()) {
            s.execute("TRUNCATE chatflow.utilisateur, chatflow.conversation, chatflow.active_storage_blobs RESTART IDENTITY CASCADE");
            s.execute("""
                    INSERT INTO chatflow.utilisateur(numero_telephone,mot_de_passe,pseudo,nom_affiche)
                    VALUES ('test1','fake','test1','Test One'),('test2','fake','test2','Test Two'),
                           ('test3','fake','test3','Test Three'),('test4','fake','test4','Test Four')
                    """);
            s.execute("INSERT INTO chatflow.conversation(nature) VALUES ('PRIVEE')");
            s.execute("INSERT INTO chatflow.participant(id_utilisateur,id_conversation) VALUES (1,1),(2,1),(4,1)");
            s.execute("UPDATE chatflow.participant SET date_sortie=CURRENT_TIMESTAMP WHERE id_utilisateur=4");
            s.execute("INSERT INTO chatflow.message(id_conversation,id_expediteur,contenu) VALUES (1,1,'fixture')");
        }
    }

    private long insert(Connection cn) throws SQLException {
        return dao.insertBlob(cn, UUID.randomUUID().toString().replace("-", ""),
                "test.txt", "text/plain", 3L, "fake-checksum");
    }

    private void link(Connection cn, long id, String recordType) throws SQLException {
        try (PreparedStatement ps = cn.prepareStatement("""
                INSERT INTO chatflow.active_storage_attachments(record_type,record_id,blob_id)
                VALUES (?,1,?)
                """)) {
            ps.setString(1, recordType); ps.setLong(2, id); ps.executeUpdate();
        }
    }

    @Test void insertionAndFindByIdKeepConnectionAndTransactionOpen() throws Exception {
        try (Connection cn = dataSource.getConnection()) {
            cn.setAutoCommit(false);
            long id = insert(cn);
            link(cn, id, "Message");
            Map<String, Object> blob = dao.findById(cn, id, 2).orElseThrow();
            assertEquals(Set.of("id", "key", "filename", "contentType", "byteSize", "checksum"), blob.keySet());
            assertEquals(id, blob.get("id"));
            assertInstanceOf(Long.class, blob.get("id"));
            assertInstanceOf(Long.class, blob.get("byteSize"));
            assertEquals(3L, blob.get("byteSize"));
            assertEquals("test.txt", blob.get("filename"));
            assertEquals("text/plain", blob.get("contentType"));
            assertEquals("fake-checksum", blob.get("checksum"));
            assertInstanceOf(String.class, blob.get("key"));
            assertFalse(cn.isClosed()); assertFalse(cn.getAutoCommit());
            assertEquals(0, count("active_storage_blobs"));
            cn.rollback();
            assertEquals(0, count("active_storage_blobs"));
        }
    }

    @Test void findByMessageReturnsZeroOneAndManyInBlobOrder() throws Exception {
        try (Connection cn = dataSource.getConnection()) {
            cn.setAutoCommit(false);
            assertTrue(dao.findByMessageId(cn, 1, 2).isEmpty());
            long first = insert(cn), second = insert(cn), ignored = insert(cn);
            link(cn, second, "Message");
            assertEquals(List.of(dao.findById(cn, second, 2).orElseThrow()), dao.findByMessageId(cn, 1, 2));
            link(cn, first, "Message"); link(cn, ignored, "Other");
            assertEquals(List.of(dao.findById(cn, first, 2).orElseThrow(), dao.findById(cn, second, 2).orElseThrow()),
                    dao.findByMessageId(cn, 1, 2));
            assertFalse(cn.isClosed()); assertFalse(cn.getAutoCommit());
            assertEquals(0, count("active_storage_blobs"));
            cn.rollback();
            assertEquals(0, count("active_storage_attachments"));
        }
    }

    @Test void missingUnauthorizedAndFormerMembersReceiveNoMetadata() throws Exception {
        try (Connection cn = dataSource.getConnection()) {
            long id = insert(cn); link(cn, id, "Message");
            assertTrue(dao.findById(cn, Long.MAX_VALUE, 2).isEmpty());
            assertTrue(dao.findByMessageId(cn, Long.MAX_VALUE, 2).isEmpty());
            for (long user : new long[]{3, 4}) {
                assertTrue(dao.findById(cn, id, user).isEmpty());
                assertTrue(dao.findByMessageId(cn, 1, user).isEmpty());
            }
        }
    }

    @Test void sqlErrorsArePropagatedInsteadOfEmptyResults() throws Exception {
        try (Connection cn = dataSource.getConnection(); Statement s = cn.createStatement()) {
            cn.setAutoCommit(false);
            s.execute("ALTER TABLE chatflow.active_storage_blobs RENAME TO unavailable_blobs");
            try {
                assertEquals("42P01", assertThrows(SQLException.class, () -> dao.findById(cn, 1, 1)).getSQLState());
            } finally { cn.rollback(); }
            s.execute("ALTER TABLE chatflow.active_storage_blobs RENAME TO unavailable_blobs");
            try {
                assertEquals("42P01", assertThrows(SQLException.class, () -> dao.findByMessageId(cn, 1, 1)).getSQLState());
            } finally { cn.rollback(); }
            assertEquals("23514", assertThrows(SQLException.class,
                    () -> dao.insertBlob(cn, "bad", "test.txt", "text/plain", -1, "checksum")).getSQLState());
            cn.rollback();
            assertFalse(cn.isClosed());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"message", "message_destinataire"})
    void uploadSqlFailureRollsBackAllRowsAndRemovesFile(String table) throws Exception {
        execute("ALTER TABLE chatflow." + table + " ADD CONSTRAINT fail_scrum122 CHECK (false) NOT VALID");
        try {
            StorageService service = new StorageService(dataSource, storage);
            SQLException error = assertThrows(SQLException.class,
                    () -> service.upload(1, 1, "rollback.txt", "text/plain", new byte[]{65, 66, 67}));
            assertEquals("23514", error.getSQLState());
            assertTrue(error.getMessage().contains("fail_scrum122"));
            assertEquals(0, count("active_storage_blobs"));
            assertEquals(1, count("message")); // Seul le message fictif initial subsiste.
            assertEquals(0, count("active_storage_attachments"));
            assertEquals(0, count("message_destinataire"));
            try (var files = Files.walk(storage)) {
                assertEquals(0, files.filter(Files::isRegularFile).count());
            }
        } finally { execute("ALTER TABLE chatflow." + table + " DROP CONSTRAINT fail_scrum122"); }
    }

    @Test void uploadThenDownloadPreservesBytesAndUsesPersistedMetadata() throws Exception {
        byte[] original = "Pièce jointe de test\n".getBytes(StandardCharsets.UTF_8);
        StorageService service = new StorageService(dataSource, storage);
        Map<String, Object> message = service.upload(1, 1, "test.txt", "text/plain", original);
        Map<?, ?> attachment = (Map<?, ?>) message.get("attachment");
        long blobId = ((Number) attachment.get("id")).longValue();
        // Un autre service et une nouvelle connexion relisent les données validées.
        Map<String, Object> download = new StorageService(dataSource, storage).download(2, blobId);
        assertEquals(Set.of("id", "filename", "contentType", "data"), download.keySet());
        assertEquals(blobId, download.get("id"));
        assertEquals("test.txt", download.get("filename"));
        assertEquals("text/plain", download.get("contentType"));
        assertArrayEquals(original, Base64.getDecoder().decode((String) download.get("data")));
        try (Connection cn = dataSource.getConnection()) {
            assertEquals(blobId, dao.findByMessageId(cn, ((Number) message.get("id")).longValue(), 2).getFirst().get("id"));
        }
        assertThrows(IllegalArgumentException.class, () -> service.download(3, blobId));
    }

    @Test void uploadsAndDownloadsVideoMessagesAndKeepsWebmVoiceNotesAsAudio() throws Exception {
        StorageService service = new StorageService(dataSource, storage);
        byte[] mp4 = new byte[]{0,0,0,24,'f','t','y','p','i','s','o','m',0,0,0,0};
        Map<String,Object> video = service.upload(1, 1, "clip.mp4", "video/mp4", mp4);
        Map<?,?> videoAttachment = (Map<?,?>) video.get("attachment");
        assertEquals("VIDEO", video.get("type"));
        assertEquals("video/mp4", videoAttachment.get("contentType"));
        Map<String,Object> downloaded = service.download(2, ((Number) videoAttachment.get("id")).longValue());
        assertEquals("video/mp4", downloaded.get("contentType"));
        assertArrayEquals(mp4, Base64.getDecoder().decode((String) downloaded.get("data")));

        byte[] webm = new byte[]{0x1a,0x45,(byte)0xdf,(byte)0xa3,0,0,0,0};
        Map<String,Object> voice = service.upload(1, 1, "voice.webm", "audio/webm", webm);
        assertEquals("AUDIO", voice.get("type"));
        assertEquals("audio/webm", ((Map<?,?>) voice.get("attachment")).get("contentType"));
    }

    @Test void rollbackFailureDoesNotHideOriginalSqlError() throws Exception {
        DataSource failingRollback = (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(dataSource, args);
                        if (!method.getName().equals("getConnection")) return result;
                        Connection real = (Connection) result;
                        return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                                (connectionProxy, connectionMethod, connectionArgs) -> {
                                    try {
                                        Object value = connectionMethod.invoke(real, connectionArgs);
                                        if (connectionMethod.getName().equals("rollback")) {
                                            throw new SQLException("Simulated rollback failure", "08006");
                                        }
                                        return value;
                                    } catch (InvocationTargetException e) { throw e.getCause(); }
                                });
                    } catch (InvocationTargetException e) { throw e.getCause(); }
                });
        execute("ALTER TABLE chatflow.message ADD CONSTRAINT fail_scrum122 CHECK (false) NOT VALID");
        try {
            SQLException error = assertThrows(SQLException.class, () -> new StorageService(failingRollback, storage)
                    .upload(1, 1, "rollback.txt", "text/plain", new byte[]{65}));
            assertEquals("23514", error.getSQLState());
            assertEquals("08006", ((SQLException) error.getSuppressed()[0]).getSQLState());
            assertEquals(0, count("active_storage_blobs"));
            assertEquals(1, count("message"));
            assertEquals(0, count("active_storage_attachments"));
        } finally { execute("ALTER TABLE chatflow.message DROP CONSTRAINT fail_scrum122"); }
    }

    @ParameterizedTest
    @ValueSource(longs = {3L, 4L})
    void uploadRejectsNonMembersBeforeWritingToDisk(long userId)
            throws Exception {

        Path uploadRoot = storage.resolve("upload-root");
        StorageService service = new StorageService(dataSource, uploadRoot);

        assertThrows(IllegalArgumentException.class, () ->
                service.upload(
                        userId,
                        1L,
                        "test.txt",
                        "text/plain",
                        "Test upload".getBytes(StandardCharsets.UTF_8)
                )
        );

        assertFalse(Files.exists(uploadRoot));
        assertEquals(0, count("active_storage_blobs"));
        assertEquals(0, count("active_storage_attachments"));
        assertEquals(1, count("message"));
    }

    @Test void missingAndDamagedFilesHaveSpecificDownloadErrors() throws Exception {
        StorageService service = new StorageService(dataSource, storage);
        Map<?, ?> result = (Map<?, ?>) service.upload(1, 1, "test.txt", "text/plain", new byte[]{65, 66}).get("attachment");
        long id = ((Number) result.get("id")).longValue();
        Path stored;
        try (var files = Files.walk(storage)) { stored = files.filter(Files::isRegularFile).findFirst().orElseThrow(); }
        Files.write(stored, new byte[]{65, 67});
        assertTrue(assertThrows(java.io.IOException.class, () -> service.download(2, id)).getMessage().contains("endommagé"));
        Files.delete(stored);
        assertTrue(assertThrows(java.io.IOException.class, () -> service.download(2, id)).getMessage().contains("introuvable"));
    }

    @Test void diskWriteFailureDoesNotCreateDatabaseRows() throws Exception {
        Path blocked = Files.writeString(storage.resolve("not-a-directory"), "preserve");
        StorageService service = new StorageService(dataSource, blocked);
        assertThrows(java.io.IOException.class, () -> service.upload(1, 1, "test.txt", "text/plain", new byte[]{65}));
        assertEquals("preserve", Files.readString(blocked));
        assertEquals(0, count("active_storage_blobs"));
        assertEquals(0, count("active_storage_attachments"));
        assertEquals(1, count("message"));
    }

    @Test void failedFileCleanupDoesNotHideTheSqlFailure() throws Exception {
        DataSource failingInsert = (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(dataSource, args);
                        if (!method.getName().equals("getConnection")) return result;
                        Connection real = (Connection) result;
                        return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                                (connectionProxy, connectionMethod, connectionArgs) -> {
                                    if (connectionMethod.getName().equals("prepareStatement")
                                            && connectionArgs[0].toString().contains("INSERT INTO chatflow.active_storage_blobs")) {
                                        Path file;
                                        try (var files = Files.walk(storage)) { file = files.filter(Files::isRegularFile).findFirst().orElseThrow(); }
                                        Files.delete(file);
                                        Files.createDirectory(file);
                                        Files.writeString(file.resolve("busy"), "cleanup failure");
                                        throw new SQLException("Original insert failure", "08006");
                                    }
                                    try { return connectionMethod.invoke(real, connectionArgs); }
                                    catch (InvocationTargetException error) { throw error.getCause(); }
                                });
                    } catch (InvocationTargetException error) { throw error.getCause(); }
                });
        SQLException error = assertThrows(SQLException.class, () -> new StorageService(failingInsert, storage)
                .upload(1, 1, "test.txt", "text/plain", new byte[]{65}));
        assertEquals("Original insert failure", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertInstanceOf(java.nio.file.DirectoryNotEmptyException.class, error.getSuppressed()[0]);
        assertEquals(0, count("active_storage_blobs"));
        assertEquals(1, count("message"));
    }

    private long count(String table) throws SQLException {
        try (Connection cn = dataSource.getConnection(); Statement s = cn.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM chatflow." + table)) {
            rs.next(); return rs.getLong(1);
        }
    }

    private void execute(String sql) throws SQLException {
        try (Connection cn = dataSource.getConnection(); Statement s = cn.createStatement()) { s.execute(sql); }
    }
}
