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

import com.chaflow.client.view.MessengerActions;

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

    private static byte[] voiceWav() throws Exception {
        var format = new javax.sound.sampled.AudioFormat(16000, 16, 1, true, false);
        try (var audio = new javax.sound.sampled.AudioInputStream(new ByteArrayInputStream(new byte[64000]), format, 32000);
             var output = new ByteArrayOutputStream()) {
            javax.sound.sampled.AudioSystem.write(audio, javax.sound.sampled.AudioFileFormat.Type.WAVE, output);
            return output.toByteArray();
        }
    }
    @Test void voiceMessagesPersistAndNotifyPrivateAndGroupWithMembershipChecks() throws Exception {
        byte[] wav = voiceWav();
        long group = ((Number) client.createGroup(alice.token(), "Voice test", List.of(bob.userId())).get("conversationId")).longValue();
        for (long id : new long[]{conversation, group}) {
            var event = new java.util.concurrent.CompletableFuture<Map<String,Object>>();
            var connected = new java.util.concurrent.CompletableFuture<Void>();
            try (var events = client.listenEvents(bob.token(), row -> {
                if ("CONNECTED".equals(row.get("event"))) connected.complete(null);
                if ("MESSAGE_RECEIVED".equals(row.get("event"))) event.complete(row);
            }, event::completeExceptionally)) {
                connected.get(5, TimeUnit.SECONDS);
                var sent = client.uploadAttachment(alice.token(), id, "message-vocal-111111.wav", "audio/wav", Base64.getEncoder().encodeToString(wav));
                assertEquals("AUDIO", sent.get("type")); event.get(5, TimeUnit.SECONDS);
                long blob = ((Number)((Map<?,?>) sent.get("attachment")).get("id")).longValue();
                assertArrayEquals(wav, Base64.getDecoder().decode(client.downloadAttachment(bob.token(), blob).get("data").toString()));
                assertThrows(SocketClient.ServerException.class, () -> client.downloadAttachment(outsider.token(), blob));
                var reconnect = client.login("+212740000002", "ChatFlow123!");
                try { assertTrue(client.messages(reconnect.token(), id).stream().anyMatch(row -> "AUDIO".equals(row.get("type")))); }
                finally { client.logout(reconnect.token()); }
            }
        }
    }
    private static <T> T fx(java.util.concurrent.Callable<T> work) throws Exception {
        var task = new java.util.concurrent.FutureTask<T>(work); javafx.application.Platform.runLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }
    private static void awaitUi(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) { if (condition.call()) return; Thread.sleep(50); }
        fail("Voice WebView timeout");
    }
    private static void captureVoiceUi(com.chaflow.client.view.MessengerView view, String name) throws Exception {
        String location = System.getProperty("chatflow.captures"); if (location == null) return;
        Thread.sleep(250); // Capture after the existing message entrance animation.
        fx(() -> {
            var image = view.root().snapshot(null, null);
            var png = new java.awt.image.BufferedImage((int)image.getWidth(), (int)image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < png.getHeight(); y++) for (int x = 0; x < png.getWidth(); x++) png.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            Files.createDirectories(Path.of(location)); javax.imageio.ImageIO.write(png, "png", Path.of(location, name + ".png").toFile()); return null;
        });
    }
    private static void clickWeb(com.chaflow.client.view.MessengerView view, String id) throws Exception {
        fx(() -> {
            var engine = view.root().getEngine();
            engine.executeScript("document.getElementById('"+id+"').scrollIntoView({block:'center', inline:'nearest'})");
            double x = ((Number)engine.executeScript("(() => { const r = document.getElementById('"+id+"').getBoundingClientRect(); return r.left + r.width/2; })()")).doubleValue();
            double y = ((Number)engine.executeScript("(() => { const r = document.getElementById('"+id+"').getBoundingClientRect(); return r.top + r.height/2; })()")).doubleValue();
            var point = view.root().localToScreen(x, y);
            var robot = new javafx.scene.robot.Robot(); robot.mouseMove(point); robot.mouseClick(javafx.scene.input.MouseButton.PRIMARY);
            return null;
        });
    }
    private static void answerVoicePermission(String text) throws Exception {
        awaitUi(() -> fx(() -> javafx.stage.Window.getWindows().stream().anyMatch(window -> window.getScene() != null
            && window.getScene().getRoot().lookupAll(".button").stream().anyMatch(node -> node instanceof javafx.scene.control.Button button && text.equals(button.getText())))));
        fx(() -> {
            javafx.stage.Window.getWindows().stream().filter(window -> window.getScene() != null)
                .flatMap(window -> window.getScene().getRoot().lookupAll(".button").stream())
                .filter(node -> node instanceof javafx.scene.control.Button button && text.equals(button.getText()))
                .map(node -> (javafx.scene.control.Button)node).findFirst().orElseThrow().fire(); return null;
        });
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="chatflow.voiceUiTests", matches="true")
    void voiceWebViewPlaybackAndRecordingControls() throws Exception {
        long group = ((Number)client.createGroup(alice.token(), "Voice UI", List.of(bob.userId())).get("conversationId")).longValue();
        javafx.application.Platform.startup(() -> javafx.application.Platform.setImplicitExit(false));
        var io = java.util.concurrent.Executors.newSingleThreadExecutor();
        var transport = new com.chaflow.client.service.SocketService(new SocketClient("127.0.0.1", port));
        var service = new com.chaflow.client.service.ChatService(transport);
        var view = fx(() -> new com.chaflow.client.view.MessengerView(bob,
            new com.chaflow.client.controller.MessengerController(service), new com.chaflow.client.controller.ChatController(service), io, () -> {}));
        var stage = fx(() -> { var window = new javafx.stage.Stage(); window.setScene(new javafx.scene.Scene(view.root(), 900, 650)); window.show(); return window; });
        var consent = java.util.prefs.Preferences.userNodeForPackage(com.chaflow.client.service.MediaPermissionService.class);
        String consentKey = "microphone." + bob.userId();
        String oldConsent = consent.get(consentKey, null);
        try {
            var constructor = com.chaflow.client.service.VoiceRecordingService.class.getDeclaredConstructor(java.util.function.Supplier.class);
            constructor.setAccessible(true);
            var fake = constructor.newInstance((java.util.function.Supplier<javax.sound.sampled.TargetDataLine>) () ->
                com.chaflow.client.service.VoiceRecordingServiceTest.microphone(new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.atomic.AtomicBoolean(), 30));
            fx(() -> { var field = view.getClass().getDeclaredField("voiceCapture"); field.setAccessible(true);
                ((com.chaflow.client.service.VoiceRecordingService)field.get(view)).close(); field.set(view, fake); return null; });
            awaitUi(() -> fx(() -> "connected".equals(view.root().getEngine().executeScript("document.getElementById('live-status').dataset.state"))));
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("document.getElementById('conversations').textContent.includes('Voice UI')"))));
            for (long id : new long[]{conversation, group}) {
                fx(() -> { view.root().getEngine().executeScript("window.chatflow.select('"+id+"')"); return null; });
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("selectedId === '"+id+"'"))));
                var delivered = client.uploadAttachment(alice.token(), id, "message-vocal-123456.wav", "audio/wav", Base64.getEncoder().encodeToString(voiceWav()));
                String blob = ((Map<?,?>) delivered.get("attachment")).get("id").toString();
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("document.getElementById('voice-play-"+blob+"') !== null"))));
                fx(() -> { view.root().getEngine().executeScript("window.voicePlayer = document.getElementById('voice-play-"+blob+"').closest('.voice-card').querySelector('audio')"); return null; });
                String playId = "voice-play-" + blob;
                assertTrue(fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!voicePlayer.controls && voicePlayer.hidden && !voicePlayer.closest('.message-bubble').querySelector('[data-download-id]') && !voicePlayer.closest('.message-bubble').textContent.includes('.wav')"))));
                clickWeb(view, playId);
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!voicePlayer.paused && voicePlayer.currentTime > 0.1 && Number(voicePlayer.closest('.voice-card').querySelector('.voice-progress').value) > 0"))));
                clickWeb(view, playId);
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voicePlayer.paused"))));
                assertTrue(fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!voicePlayer.closest('.message-bubble').classList.contains('message-sent')"))));
                fx(() -> { view.root().getEngine().executeScript("voicePlayer.src = 'file:///tmp/chatflow-voice-missing-test.wav'"); return null; });
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voicePlayer.error !== null && voicePlayer.closest('.voice-card').textContent.includes('réessayer')"))));
                clickWeb(view, playId);
                try {
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!voicePlayer.paused && voicePlayer.currentTime > 0.1 && !voicePlayer.src.includes('missing-test')"))));
                } catch (AssertionError error) {
                    throw new AssertionError(fx(() -> view.root().getEngine().executeScript("JSON.stringify({paused:voicePlayer.paused, ready:voicePlayer.readyState, time:voicePlayer.currentTime, error:voicePlayer.error?.code, replaced:!voicePlayer.src.includes('missing-test'), state:voicePlayer.closest('.voice-card').querySelector('.voice-state').textContent})")).toString(), error);
                }
                clickWeb(view, playId);
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voicePlayer.paused"))));
                clickWeb(view, playId);
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voicePlayer.ended && voicePlayer.closest('.voice-card').textContent.includes('Terminé')"))));
                String uri = fx(() -> view.root().getEngine().executeScript("voicePlayer.src").toString());
                fx(() -> { view.root().getEngine().executeScript("window.chatflow.select('"+id+"')"); return null; });
                awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voicePlayer.isConnected"))));
                assertEquals(uri, fx(() -> view.root().getEngine().executeScript("voicePlayer.src").toString()), "History refresh must reuse the authenticated preview");
            }
            fx(() -> {
                var callsField = view.getClass().getDeclaredField("calls"); callsField.setAccessible(true);
                Object calls = callsField.get(view);
                var call = calls.getClass().getDeclaredField("activeCallId"); call.setAccessible(true); call.setLong(calls, 123);
                try { assertThrows(IllegalStateException.class, () -> new MessengerActions(view).startVoiceRecording(Long.toString(group))); }
                finally { call.setLong(calls, -1); }
                return null;
            });
            captureVoiceUi(view, "voice-received-group");
            consent.putBoolean(consentKey, false);
            clickWeb(view, "voice-record");
            answerVoicePermission("Refuser");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voiceState === 'idle' && !document.getElementById('status').hidden"))));
            clickWeb(view, "voice-record"); answerVoicePermission("Autoriser");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voiceState === 'recording' && !document.getElementById('voice-panel').hidden && !document.getElementById('voice-record').disabled"))));
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("document.getElementById('voice-duration').textContent === '0:01'"))));
            clickWeb(view, "voice-record");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voiceState === 'ready' && !document.getElementById('voice-send').disabled"))));
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("document.querySelector('#voice-draft audio')?.readyState >= 1"))));
            clickWeb(view, "voice-play-draft");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!document.querySelector('#voice-draft audio').paused"))));
            clickWeb(view, "voice-play-draft");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("document.querySelector('#voice-draft audio').paused"))));
            captureVoiceUi(view, "voice-draft");
            int before = client.messages(bob.token(), group).size();
            clickWeb(view, "voice-send");
            awaitUi(() -> client.messages(bob.token(), group).size() == before + 1);
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("!attachmentBusy && document.querySelector('.message-sent .voice-card') !== null && document.getElementById('conversations').textContent.includes('Message vocal')"))));
            captureVoiceUi(view, "voice-sent-group");
            clickWeb(view, "voice-record");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voiceState === 'recording'"))));
            clickWeb(view, "voice-cancel");
            awaitUi(() -> fx(() -> Boolean.TRUE.equals(view.root().getEngine().executeScript("voiceState === 'idle' && document.getElementById('voice-panel').hidden"))));
            assertEquals(before + 1, client.messages(bob.token(), group).size(), "Cancellation must not upload");
        } finally {
            if (oldConsent == null) consent.remove(consentKey); else consent.put(consentKey, oldConsent);
            var cleanup = fx(() -> { var task = view.detach(); view.root().getEngine().load(null); stage.close(); return task; });
            cleanup.run();
            var previews = view.getClass().getDeclaredField("voicePreviews"); previews.setAccessible(true);
            assertTrue(((java.util.Set<?>)previews.get(view)).isEmpty(), "Temporary audio files must be released");
            io.shutdownNow(); transport.close(); javafx.application.Platform.exit();
        }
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
