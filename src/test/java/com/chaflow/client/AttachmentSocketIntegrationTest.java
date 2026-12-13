package com.chaflow.client;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.*;

/** Real server process, isolated PostgreSQL and storage, including actual TCP truncation. */
@TestMethodOrder(MethodOrderer.MethodName.class)
class AttachmentSocketIntegrationTest {
    @TempDir static Path directory;
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    static final PGSimpleDataSource DB = new PGSimpleDataSource();
    static Process server;
    static int port;
    static Path storage;
    static SocketClient client;
    static SocketClient.AuthResult alice;
    static SocketClient.AuthResult bob;
    static SocketClient.AuthResult outsider;
    static long conversation;

    @BeforeAll static void start() throws Exception {
        POSTGRES.start();
        DB.setUrl(POSTGRES.getJdbcUrl());
        DB.setUser(POSTGRES.getUsername());
        DB.setPassword(POSTGRES.getPassword());
        try (ServerSocket free = new ServerSocket(0)) { port = free.getLocalPort(); }
        storage = directory.resolve("storage");
        Files.createDirectories(storage);
        ProcessBuilder launch = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                "com.chaflow.server.SocketServer");
        launch.environment().putAll(Map.of("CHAFLOW_PORT", Integer.toString(port),
                "DB_URL", POSTGRES.getJdbcUrl(), "DB_USER", POSTGRES.getUsername(),
                "DB_PASSWORD", POSTGRES.getPassword(), "CHAFLOW_STORAGE_ROOT", storage.toString()));
        server = launch.redirectErrorStream(true).redirectOutput(directory.resolve("server.log").toFile()).start();
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            while (true) {
                assertTrue(server.isAlive(), () -> {
                    try { return Files.readString(directory.resolve("server.log")); }
                    catch (IOException error) { return error.toString(); }
                });
                try (Socket ignored = new Socket("127.0.0.1", port)) { break; }
                catch (ConnectException error) { Thread.sleep(50); }
            }
        });
        client = new SocketClient("127.0.0.1", port);
        alice = client.register("+212740000001", "scrum105_alice", "Alice SCRUM105", "ChatFlow123!");
        bob = client.register("+212740000002", "scrum105_bob", "Bob SCRUM105", "ChatFlow123!");
        outsider = client.register("+212740000003", "scrum105_outside", "Outside SCRUM105", "ChatFlow123!");
        assertTrue(alice.successful(), alice.message());
        assertTrue(bob.successful(), bob.message());
        assertTrue(outsider.successful(), outsider.message());
        conversation = client.openDirect(alice.token(), bob.userId());
    }

    @AfterAll static void stop() throws Exception {
        if (client != null) client.close();
        if (server != null) {
            server.destroy();
            if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly();
        }
        POSTGRES.stop();
    }

    @Test void accessDeniedAndMissingBlobHaveAControlledResponse() throws Exception {
        long id = upload();
        assertTrue(assertThrows(SocketClient.ServerException.class,
                () -> client.downloadAttachment(outsider.token(), id)).getMessage().contains("non autorisé"));
        assertTrue(assertThrows(SocketClient.ServerException.class,
                () -> client.downloadAttachment(bob.token(), Long.MAX_VALUE)).getMessage().contains("introuvable"));
    }

    @Test void damagedStoredBytesAreRejectedOverTheSocket() throws Exception {
        long id = upload();
        Files.writeString(stored(id), "damaged");
        String error = assertThrows(SocketClient.ServerException.class,
                () -> client.downloadAttachment(bob.token(), id)).getMessage();
        assertTrue(error.contains("endommagé"), error);
    }

    @Test void diskWriteFailureHasNoRowsOrIncompleteFilesAndCanBeRetried() throws Exception {
        Files.createDirectories(storage);
        Path backup = directory.resolve("saved-storage");
        Files.move(storage, backup);
        Files.writeString(storage, "blocked storage");
        long beforeBlobs = count("active_storage_blobs");
        long beforeMessages = count("message");
        try {
            String error = assertThrows(SocketClient.ServerException.class, AttachmentSocketIntegrationTest::upload).getMessage();
            assertTrue(error.contains("lire ou enregistrer"), error);
            assertFalse(error.contains(storage.toString()));
            assertEquals(beforeBlobs, count("active_storage_blobs"));
            assertEquals(beforeMessages, count("message"));
        } finally {
            Files.delete(storage);
            Files.move(backup, storage);
        }
        long id = upload();
        assertArrayEquals("attachment".getBytes(StandardCharsets.UTF_8), downloaded(id));
    }

    @Test void incompleteUploadAtEofIsNotPersisted() throws Exception {
        long before = count("active_storage_blobs");
        String request = "UPLOAD_ATTACHMENT\t" + encode(alice.token()) + "\t" + encode(Long.toString(conversation))
                + "\t" + encode("truncated.txt") + "\t" + encode("text/plain")
                + "\t" + encode(Base64.getEncoder().encodeToString("partial".getBytes(StandardCharsets.UTF_8)));
        try (Socket peer = new Socket("127.0.0.1", port)) {
            peer.setSoTimeout(3000);
            peer.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            peer.getOutputStream().flush();
            peer.shutdownOutput(); // The frame is valid Base64 but its newline never arrived.
            assertEquals(-1, peer.getInputStream().read());
        }
        assertEquals(before, count("active_storage_blobs"));
        long id = upload();
        assertArrayEquals("attachment".getBytes(StandardCharsets.UTF_8), downloaded(id));
    }

    @Test void missingStoredFileHasASpecificResponse() throws Exception {
        long id = upload();
        Files.delete(stored(id));
        String error = assertThrows(SocketClient.ServerException.class,
                () -> client.downloadAttachment(bob.token(), id)).getMessage();
        assertTrue(error.contains("introuvable sur le serveur"), error);
    }

    @Test void permissionFailureIsReportedWithoutExposingTheServerPath() throws Exception {
        long id = upload();
        Path file = stored(id);
        Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
        try {
            Files.setPosixFilePermissions(file, Set.of());
            Assumptions.assumeFalse(Files.isReadable(file), "This account bypasses filesystem permissions");
            String error = assertThrows(SocketClient.ServerException.class,
                    () -> client.downloadAttachment(bob.token(), id)).getMessage();
            assertTrue(error.contains("accès refusé"), error);
            assertFalse(error.contains(file.toString()));
        } finally { Files.setPosixFilePermissions(file, permissions); }
        assertArrayEquals("attachment".getBytes(StandardCharsets.UTF_8), downloaded(id));
    }

    @Test void sqlFailureRollsBackAndCleansPhysicalFileOverTheSocket() throws Exception {
        long beforeBlobs = count("active_storage_blobs");
        long beforeMessages = count("message");
        long beforeFiles;
        try (var paths = Files.walk(storage)) { beforeFiles = paths.filter(Files::isRegularFile).count(); }
        execute("ALTER TABLE chatflow.message ADD CONSTRAINT fail_scrum105 CHECK(false) NOT VALID");
        try {
            String error = assertThrows(SocketClient.ServerException.class, AttachmentSocketIntegrationTest::upload).getMessage();
            assertTrue(error.contains("données"), error);
            assertFalse(error.contains("fail_scrum105"));
            assertEquals(beforeBlobs, count("active_storage_blobs"));
            assertEquals(beforeMessages, count("message"));
            try (var paths = Files.walk(storage)) { assertEquals(beforeFiles, paths.filter(Files::isRegularFile).count()); }
        } finally { execute("ALTER TABLE chatflow.message DROP CONSTRAINT fail_scrum105"); }
        assertTrue(upload() > 0);
    }

    private static long upload() throws IOException {
        Map<?, ?> file = (Map<?, ?>) client.uploadAttachment(alice.token(), conversation, "test.txt", "text/plain",
                Base64.getEncoder().encodeToString("attachment".getBytes(StandardCharsets.UTF_8))).get("attachment");
        return ((Number) file.get("id")).longValue();
    }
    private static byte[] downloaded(long id) throws IOException {
        return Base64.getDecoder().decode(client.downloadAttachment(bob.token(), id).get("data").toString());
    }
    private static Path stored(long id) throws SQLException {
        try (Connection connection = DB.getConnection(); PreparedStatement query = connection.prepareStatement(
                "SELECT key FROM chatflow.active_storage_blobs WHERE id=?")) {
            query.setLong(1, id);
            try (ResultSet result = query.executeQuery()) {
                assertTrue(result.next());
                String key = result.getString(1);
                return storage.resolve(key.substring(0, 2)).resolve(key.substring(2, 4)).resolve(key);
            }
        }
    }
    private static long count(String table) throws SQLException {
        try (Connection connection = DB.getConnection(); Statement query = connection.createStatement();
             ResultSet result = query.executeQuery("SELECT count(*) FROM chatflow." + table)) {
            result.next(); return result.getLong(1);
        }
    }
    private static void execute(String sql) throws SQLException {
        try (Connection connection = DB.getConnection(); Statement statement = connection.createStatement()) { statement.execute(sql); }
    }
    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
