package com.chaflow.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Tests du vrai serveur TCP, sans interface JavaFX ni ressources de développement. */
@Timeout(90)
class SocketAttachmentIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] CONTENT = "Pièce jointe : été\nDeuxième ligne\tfin\n".getBytes(StandardCharsets.UTF_8);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("scrum126_test").withUsername("scrum126_test").withPassword("test-only");
    private static PGSimpleDataSource dataSource;
    @TempDir Path temporary;
    private Process server;
    private Path log;
    private int port;
    private JsonNode alice;
    private JsonNode bob;
    private long conversation;

    @BeforeAll static void startDatabase() {
        try {
            POSTGRES.start();
            dataSource = new PGSimpleDataSource();
            dataSource.setUrl(POSTGRES.getJdbcUrl());
            dataSource.setUser(POSTGRES.getUsername());
            dataSource.setPassword(POSTGRES.getPassword());
            // Le schéma doit exister avant le premier TRUNCATE. Aucune migration n'est modifiée.
            Flyway.configure().dataSource(dataSource).schemas("chatflow").defaultSchema("chatflow")
                    .locations("classpath:db/migration").load().migrate();
        } catch (RuntimeException | Error failure) {
            try { POSTGRES.stop(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @AfterAll static void stopDatabase() { POSTGRES.stop(); }

    @BeforeEach void startServerAndCreateAccounts() throws Exception {
        // Cette DataSource ne pointe que vers le conteneur créé par cette classe.
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE chatflow.utilisateur, chatflow.conversation, chatflow.active_storage_blobs RESTART IDENTITY CASCADE");
        }
        // La production refuse le port 0 : la réservation est libérée juste avant son lancement.
        try (ServerSocket reservation = new ServerSocket(0)) { port = reservation.getLocalPort(); }
        log = temporary.resolve("server.log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, SocketServer.class.getName());
        builder.directory(temporary.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("DB_URL", POSTGRES.getJdbcUrl());
        builder.environment().put("DB_USER", POSTGRES.getUsername());
        builder.environment().put("DB_PASSWORD", POSTGRES.getPassword());
        builder.environment().put("CHAFLOW_PORT", Integer.toString(port));
        builder.environment().put("CHAFLOW_STORAGE_ROOT", temporary.resolve("storage").toString());
        server = builder.start();
        // Attente conditionnelle bornée : le message est émis après le bind du ServerSocket.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.readString(log).contains("ChaFlow socket server listening on port " + port)) {
            assertTrue(server.isAlive(), () -> "Le serveur a quitté prématurément :\n" + logs());
            assertTrue(System.nanoTime() < deadline, () -> "Démarrage trop long :\n" + logs());
            server.waitFor(50, TimeUnit.MILLISECONDS);
        }
        alice = ok("REGISTER", "+212611126001", "alice126", "Alice Test", "ChatFlow126!");
        bob = ok("REGISTER", "+212611126002", "bob126", "Bob Test", "ChatFlow126!");
        assertNotEquals(alice.path("id").asLong(), bob.path("id").asLong());
        conversation = ok("OPEN_DIRECT", token(alice), bob.path("id").asText()).path("conversationId").asLong();
        assertTrue(conversation > 0);
    }

    @AfterEach void stopServer() throws Exception {
        // L'arrêt du processus libère aussi les threads et descripteurs du serveur sans API stop().
        if (server != null) {
            server.destroy();
            try {
                if (!server.waitFor(5, TimeUnit.SECONDS)) {
                    server.destroyForcibly();
                    assertTrue(server.waitFor(5, TimeUnit.SECONDS), "La JVM serveur doit être terminée");
                }
            } finally {
                if (server.isAlive()) server.destroyForcibly();
            }
        }
    }

    @Test void uploadAttachmentShouldSucceed() throws Exception {
        JsonNode message = upload();
        assertTrue(message.path("id").asLong() > 0);
        assertEquals(alice.path("id").asLong(), message.path("senderId").asLong());
        assertEquals("FICHIER", message.path("type").asText());
        assertEquals("piece.txt", message.path("content").asText());
        JsonNode attachment = message.path("attachment");
        assertTrue(attachment.path("id").asLong() > 0);
        assertEquals("piece.txt", attachment.path("filename").asText());
        assertEquals("text/plain", attachment.path("contentType").asText());
        assertEquals(CONTENT.length, attachment.path("byteSize").asInt());
    }

    @Test void downloadAttachmentShouldPreserveContent() throws Exception {
        String blobId = upload().path("attachment").path("id").asText();
        JsonNode downloaded = ok("DOWNLOAD_ATTACHMENT", token(bob), blobId);
        assertEquals(blobId, downloaded.path("id").asText());
        assertEquals("piece.txt", downloaded.path("filename").asText());
        assertEquals("text/plain", downloaded.path("contentType").asText());
        assertArrayEquals(CONTENT, Base64.getDecoder().decode(downloaded.path("data").asText()));
    }

    @Test void uploadAttachmentShouldNotifyReceiver() throws Exception {
        try (Peer events = new Peer()) {
            events.send("EVENTS", token(bob));
            assertEquals("CONNECTED", events.read("OK").path("eventChannel").asText());
            // Le premier OK précède l'inscription : seul cet événement garantit l'abonnement actif.
            assertEquals("CONNECTED", events.read("EVENT").path("event").asText());
            JsonNode uploaded = upload();
            JsonNode event = events.read("EVENT");
            assertEquals("MESSAGE_RECEIVED", event.path("event").asText());
            assertEquals(conversation, event.path("data").path("conversationId").asLong());
            assertEquals(uploaded, event.path("data").path("message"));
            assertEquals(alice.path("id").asLong(), event.path("data").path("message").path("senderId").asLong());
        }
    }

    @Test void attachmentShouldRejectInvalidSession() throws Exception {
        String blobId = upload().path("attachment").path("id").asText();
        String revoked = token(alice);
        ok("LOGOUT", revoked);
        // Il n'existe pas de TTL : LOGOUT permet de tester une session réellement révoquée.
        for (String invalid : new String[]{"unknown-session", revoked}) {
            error("Session expired. Please sign in again.", "UPLOAD_ATTACHMENT", invalid,
                    Long.toString(conversation), "piece.txt", "text/plain", Base64.getEncoder().encodeToString(CONTENT));
            error("Session expired. Please sign in again.", "DOWNLOAD_ATTACHMENT", invalid, blobId);
        }
        assertEquals(1, ok("MESSAGES", token(bob), Long.toString(conversation)).size());
        assertArrayEquals(CONTENT, Base64.getDecoder().decode(
                ok("DOWNLOAD_ATTACHMENT", token(bob), blobId).path("data").asText()));
    }

    @Test void textMessagingShouldWorkAfterAttachmentTransfer() throws Exception {
        String blobId = upload().path("attachment").path("id").asText();
        ok("DOWNLOAD_ATTACHMENT", token(bob), blobId);
        JsonNode first = ok("SEND_MESSAGE", token(alice), Long.toString(conversation), "Bonjour après transfert");
        JsonNode second = ok("SEND_MESSAGE", token(bob), Long.toString(conversation), "Bien reçu !");
        for (JsonNode account : new JsonNode[]{alice, bob}) {
            JsonNode history = ok("MESSAGES", token(account), Long.toString(conversation));
            assertEquals(3, history.size());
            assertEquals(first.path("id"), history.get(1).path("id"));
            assertEquals("Bonjour après transfert", history.get(1).path("content").asText());
            assertEquals(alice.path("id"), history.get(1).path("senderId"));
            assertEquals(second.path("id"), history.get(2).path("id"));
            assertEquals("Bien reçu !", history.get(2).path("content").asText());
            assertEquals(bob.path("id"), history.get(2).path("senderId"));
        }
    }

    @Test void attachmentShouldRejectIncompleteRequest() throws Exception {
        error("Invalid request format.", "UPLOAD_ATTACHMENT", token(alice), Long.toString(conversation), "piece.txt", "text/plain");
        error("Invalid request format.", "DOWNLOAD_ATTACHMENT", token(bob));
        assertTrue(ok("MESSAGES", token(bob), Long.toString(conversation)).isEmpty());
        assertTrue(server.isAlive(), "Une requête invalide ne doit pas arrêter la JVM");
        // Une opération réussie après les erreurs prouve que le serveur continue réellement à traiter.
        String blobId = upload().path("attachment").path("id").asText();
        assertArrayEquals(CONTENT, Base64.getDecoder().decode(
                ok("DOWNLOAD_ATTACHMENT", token(bob), blobId).path("data").asText()));
    }

    private JsonNode upload() throws Exception {
        return ok("UPLOAD_ATTACHMENT", token(alice), Long.toString(conversation), "piece.txt", "text/plain",
                Base64.getEncoder().encodeToString(CONTENT));
    }

    private static String token(JsonNode account) { return account.path("token").asText(); }

    private JsonNode ok(String command, String... fields) throws Exception {
        try (Peer peer = new Peer()) { peer.send(command, fields); return peer.read("OK"); }
    }

    private void error(String expected, String command, String... fields) throws Exception {
        try (Peer peer = new Peer()) {
            peer.send(command, fields);
            assertEquals(expected, peer.payload("ERROR"));
        }
    }

    private String logs() {
        try { return Files.readString(log); }
        catch (IOException failure) { return "Lecture des logs impossible : " + failure; }
    }

    /** Transport seulement : les règles métier restent exécutées dans le vrai serveur. */
    private final class Peer implements AutoCloseable {
        private final Socket socket = new Socket();
        private final BufferedReader reader;
        private final BufferedWriter writer;

        Peer() throws IOException {
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
                socket.setSoTimeout(5000);
                reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            } catch (IOException failure) {
                try { socket.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        void send(String command, String... fields) throws IOException {
            writer.write(command);
            for (String field : fields) {
                writer.write('\t');
                writer.write(Base64.getUrlEncoder().withoutPadding().encodeToString(field.getBytes(StandardCharsets.UTF_8)));
            }
            writer.newLine();
            writer.flush();
        }

        String payload(String expectedStatus) throws IOException {
            String line = reader.readLine();
            assertNotNull(line, () -> "Connexion fermée sans réponse :\n" + logs());
            String[] frame = line.split("\t", -1);
            assertEquals(2, frame.length, "Une trame doit avoir un statut et une charge utile");
            String decoded = new String(Base64.getUrlDecoder().decode(frame[1]), StandardCharsets.UTF_8);
            assertEquals(expectedStatus, frame[0], () -> decoded + "\n" + logs());
            return decoded;
        }

        JsonNode read(String status) throws IOException { return JSON.readTree(payload(status)); }
        @Override public void close() throws IOException { socket.close(); }
    }
}
