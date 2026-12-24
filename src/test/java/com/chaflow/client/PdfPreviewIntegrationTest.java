package com.chaflow.client;

import com.chaflow.client.controller.ChatController;
import com.chaflow.client.controller.MessengerController;
import com.chaflow.client.service.ChatService;
import com.chaflow.client.service.PdfPreviewService;
import com.chaflow.client.service.SocketService;
import com.chaflow.client.view.MessengerView;
import com.chaflow.shared.AttachmentFiles;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.junit.jupiter.api.Assertions.*;

/** Uses only loopback TCP, an isolated database and temporary attachment storage. */
@org.junit.jupiter.api.TestMethodOrder(org.junit.jupiter.api.MethodOrderer.OrderAnnotation.class)
class PdfPreviewIntegrationTest {
    @TempDir static Path directory;
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    static Process server;
    static int port;
    static SocketClient socket;
    static SocketClient.AuthResult alice, bob, outsider;
    static long direct, group;
    static byte[] pdf;
    static final String NAME = "Compte-rendu_" + "document_".repeat(16) + ".pdf";

    @BeforeAll static void start() throws Exception {
        POSTGRES.start();
        try (ServerSocket free = new ServerSocket(0)) { port = free.getLocalPort(); }
        ProcessBuilder launch = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                "com.chaflow.server.SocketServer");
        launch.environment().putAll(Map.of("CHAFLOW_PORT", Integer.toString(port), "DB_URL", POSTGRES.getJdbcUrl(),
                "DB_USER", POSTGRES.getUsername(), "DB_PASSWORD", POSTGRES.getPassword(),
                "CHAFLOW_STORAGE_ROOT", directory.resolve("storage").toString()));
        Path log = directory.resolve("server.log");
        server = launch.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTimeoutPreemptively(Duration.ofSeconds(25), () -> {
            while (true) {
                assertTrue(server.isAlive(), () -> {
                    try { return Files.readString(log); } catch (Exception error) { return error.toString(); }
                });
                try (Socket ignored = new Socket("127.0.0.1", port)) { break; }
                catch (ConnectException error) { Thread.sleep(50); }
            }
        });
        socket = new SocketClient("127.0.0.1", port);
        alice = socket.register("+212750000001", "pdf_alice", "Alice PDF", "ChatFlow123!");
        bob = socket.register("+212750000002", "pdf_bob", "Bob PDF", "ChatFlow123!");
        outsider = socket.register("+212750000003", "pdf_outsider", "Outside PDF", "ChatFlow123!");
        assertTrue(alice.successful()); assertTrue(bob.successful()); assertTrue(outsider.successful());
        direct = socket.openDirect(alice.token(), bob.userId());
        group = ((Number) socket.createGroup(alice.token(), "Équipe PDF", List.of(bob.userId())).get("conversationId")).longValue();
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            for (int i = 0; i < 3; i++) {
                PDPage page = new PDPage(); document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.setNonStrokingColor(96 / 255f, 66 / 255f, 206 / 255f);
                    content.addRect(36, 540, 540, 170); content.fill();
                    content.beginText(); content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 24);
                    content.newLineAtOffset(54, 480); content.showText("ChatFlow - Document PDF - Page " + (i + 1)); content.endText();
                }
            }
            document.save(output); pdf = output.toByteArray();
        }
    }

    @AfterAll static void stop() throws Exception {
        if (socket != null) socket.close();
        if (server != null) { server.destroy(); if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly(); }
        POSTGRES.stop();
    }

    private static long upload(long conversation) throws Exception {
        Map<String, Object> message = socket.uploadAttachment(alice.token(), conversation, NAME, "application/pdf",
                Base64.getEncoder().encodeToString(pdf));
        return ((Number) ((Map<?, ?>) message.get("attachment")).get("id")).longValue();
    }

    @Test @org.junit.jupiter.api.Order(2) void authenticatedPrivateAndGroupHistorySurvivesReconnectAndKeepsDownloadBytesAndName() throws Exception {
        for (long conversation : new long[]{direct, group}) {
            long id = upload(conversation);
            assertTrue(socket.messages(bob.token(), conversation).stream().anyMatch(row -> row.get("attachment") != null));
            java.util.concurrent.atomic.AtomicInteger transfers = new java.util.concurrent.atomic.AtomicInteger();
            try (PdfPreviewService sender = new PdfPreviewService(blob -> socket.downloadAttachment(alice.token(), blob));
                 PdfPreviewService receiver = new PdfPreviewService(blob -> { transfers.incrementAndGet(); return socket.downloadAttachment(bob.token(), blob); });
                 PdfPreviewService denied = new PdfPreviewService(blob -> socket.downloadAttachment(outsider.token(), blob))) {
                assertEquals(3, sender.thumbnail(id).get(10, TimeUnit.SECONDS).pages());
                assertEquals(3, receiver.thumbnail(id).get(10, TimeUnit.SECONDS).pages());
                assertThrows(java.util.concurrent.ExecutionException.class, () -> denied.thumbnail(id).get(10, TimeUnit.SECONDS));
                receiver.page(id, 0).get(10, TimeUnit.SECONDS);
                receiver.page(id, 1).get(10, TimeUnit.SECONDS);
                assertEquals(1, transfers.get(), "One real Socket transfer for thumbnail and consultation");
                transfers.incrementAndGet();
                Map<String, Object> downloaded = socket.downloadAttachment(bob.token(), id);
                assertEquals(2, transfers.get(), "Manual save intentionally revalidates on server with a second transfer");
                System.out.println("PDF transfers: preview+consultation=1; with authenticated save=2");
                assertEquals(NAME, downloaded.get("filename"));
                Path destination = directory.resolve(NAME);
                AttachmentFiles.save(destination, Base64.getDecoder().decode(downloaded.get("data").toString()), Files.exists(destination));
                assertArrayEquals(pdf, Files.readAllBytes(destination));
            }
            var reconnect = socket.login("+212750000002", "ChatFlow123!");
            assertTrue(reconnect.successful());
            try (PdfPreviewService fresh = new PdfPreviewService(blob -> socket.downloadAttachment(reconnect.token(), blob))) {
                assertEquals(3, fresh.thumbnail(id).get(10, TimeUnit.SECONDS).pages());
            } finally { socket.logout(reconnect.token()); }
        }
    }

    @Test @EnabledIfSystemProperty(named = "chatflow.legacyIsolated", matches = "true")
    void legacyGraphicsAgainstIsolatedServer() throws Exception {
        System.setProperty("chaflow.host", "127.0.0.1");
        System.setProperty("chaflow.port", Integer.toString(port));
        JavaFxSocketIntegrationTest.startJavaFx();
        try {
            var tests = new JavaFxSocketIntegrationTest();
            assertAll("Existing graphical scenarios, unchanged assertions",
                () -> tests.openConversationUpdatesCallButtonsWhenPeerLogsOutAndBackIn(),
                () -> tests.twoJavaFxClientsUseRealServerAndReleaseResourcesThroughFailures());
        } finally { JavaFxSocketIntegrationTest.stopJavaFx(); }
    }

    private static <T> T fx(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task); Platform.runLater(future);
        return future.get(5, TimeUnit.SECONDS);
    }
    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) { if (condition.call()) return; Thread.sleep(50); }
        fail("WebView condition timed out");
    }

    private static final class Client implements AutoCloseable {
        final java.util.concurrent.ExecutorService io = Executors.newSingleThreadExecutor();
        final SocketService transport = new SocketService(new SocketClient("127.0.0.1", port));
        MessengerView view;
        Stage stage;
        Client(SocketClient.AuthResult account, int x) throws Exception {
            fx(() -> {
                ChatService chat = new ChatService(transport);
                view = new MessengerView(account, new MessengerController(chat), new ChatController(chat), io, () -> {});
                stage = new Stage(); stage.setScene(new Scene(view.root(), 680, 650)); stage.setX(x); stage.show(); return null;
            });
            await(() -> is("typeof window.chatflow === 'object' && document.querySelector('.conversation-row') !== null && document.getElementById('live-status').dataset.state === 'connected'"));
        }
        Object script(String code) throws Exception { return fx(() -> view.root().getEngine().executeScript(code)); }
        boolean is(String code) throws Exception { return Boolean.TRUE.equals(script(code)); }
        void select(long id) throws Exception {
            script("window.chatflow.select('" + id + "')");
            await(() -> is("selectedId === '" + id + "'"));
        }
        void capture(String name) throws Exception {
            String root = System.getProperty("chatflow.captures"); if (root == null) return;
            Thread.sleep(250);
            fx(() -> {
                var image = view.root().snapshot(null, null);
                BufferedImage png = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < png.getHeight(); y++) for (int x = 0; x < png.getWidth(); x++) png.setRGB(x, y, image.getPixelReader().getArgb(x, y));
                Files.createDirectories(Path.of(root)); ImageIO.write(png, "png", Path.of(root, name + ".png").toFile()); return null;
            });
        }
        @Override public void close() throws Exception {
            Runnable cleanup = fx(() -> { Runnable task = view.detach(); view.root().getEngine().load(null); stage.close(); return task; });
            cleanup.run(); io.shutdownNow(); transport.close();
        }
    }

    @Test @org.junit.jupiter.api.Order(1) @EnabledIfSystemProperty(named = "chatflow.pdfUiTests", matches = "true")
    void realWebViewsShowAutomaticPrivateAndGroupPdfCardsImagesAndCompactNotifications() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(() -> { Platform.setImplicitExit(false); ready.countDown(); });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        try (Client a = new Client(alice, 0); Client b = new Client(bob, 690)) {
            a.select(direct); b.select(direct);
            a.script("window.chatflow.upload('" + direct + "', '" + NAME + "', 'application/pdf', '"
                    + Base64.getEncoder().encodeToString(pdf) + "')");
            await(() -> a.is("document.querySelector('.pdf-thumbnail img') !== null") && b.is("document.querySelector('.pdf-thumbnail img') !== null"));
            String id = a.script("document.querySelector('[data-pdf-id]').dataset.pdfId").toString();
            String rendered = "document.querySelector('button[data-pdf-id=\"" + id + "\"] img') !== null";
            await(() -> a.is(rendered) && b.is(rendered));
            assertTrue(a.is("document.querySelector('[data-pdf-summary]').textContent.includes('3 pages')"));
            assertTrue(a.is("document.querySelector('.attachment-file-name').title.endsWith('.pdf')"));
            assertTrue(a.is("document.querySelector('.attachment-file-download').textContent === '' && document.querySelector('.attachment-file-download svg') !== null"));
            assertTrue(a.is("document.querySelector('.attachment-file-download').getBoundingClientRect().width === 36"));
            a.capture("pdf-private-alice"); b.capture("pdf-private-bob");
            a.script("document.querySelector('[data-pdf-id]').click()");
            await(() -> fx(() -> Stage.getWindows().stream().anyMatch(window -> window instanceof Stage s && "Document PDF · ChatFlow".equals(s.getTitle()))));
            await(() -> fx(() -> Stage.getWindows().stream().filter(window -> window instanceof Stage)
                    .map(window -> (Stage) window).filter(window -> "Document PDF · ChatFlow".equals(window.getTitle()))
                    .anyMatch(window -> window.getScene().getRoot().lookupAll(".label").stream().anyMatch(node -> node instanceof javafx.scene.control.Label label && "1 / 3".equals(label.getText())))));
            fx(() -> {
                Stage document = (Stage) Stage.getWindows().stream().filter(window -> window instanceof Stage stage && "Document PDF · ChatFlow".equals(stage.getTitle())).findFirst().orElseThrow();
                document.getScene().getRoot().lookupAll(".button").stream().filter(node -> node instanceof javafx.scene.control.Button button && "Page suivante".equals(button.getText()))
                        .map(node -> (javafx.scene.control.Button) node).findFirst().orElseThrow().fire();
                return null;
            });
            await(() -> fx(() -> Stage.getWindows().stream().filter(window -> window instanceof Stage)
                    .map(window -> (Stage) window).filter(window -> "Document PDF · ChatFlow".equals(window.getTitle()))
                    .anyMatch(window -> window.getScene().getRoot().lookupAll(".label").stream().anyMatch(node -> node instanceof javafx.scene.control.Label label && "2 / 3".equals(label.getText())))));
            fx(() -> {
                var field = MessengerView.class.getDeclaredField("pdfDocument"); field.setAccessible(true);
                Object documentView = field.get(a.view);
                var load = documentView.getClass().getDeclaredMethod("load", int.class); load.setAccessible(true);
                load.invoke(documentView, 999);
                return null;
            });
            await(() -> fx(() -> Stage.getWindows().stream().filter(window -> window instanceof Stage)
                .map(window -> (Stage) window).filter(window -> "Document PDF · ChatFlow".equals(window.getTitle()))
                .anyMatch(window -> window.getScene().getRoot().lookupAll(".button").stream()
                    .anyMatch(node -> node instanceof javafx.scene.control.Button button && "Réessayer".equals(button.getText()) && button.isVisible()))));
            fx(() -> {
                Stage document = (Stage) Stage.getWindows().stream().filter(window -> window instanceof Stage stage && "Document PDF · ChatFlow".equals(stage.getTitle())).findFirst().orElseThrow();
                var buttons = document.getScene().getRoot().lookupAll(".button");
                assertTrue(buttons.stream().anyMatch(node -> node instanceof javafx.scene.control.Button button && "Page précédente".equals(button.getText()) && !button.isDisabled()));
                assertTrue(buttons.stream().anyMatch(node -> node instanceof javafx.scene.control.Button button && "Page suivante".equals(button.getText()) && !button.isDisabled()));
                return null;
            });
            a.select(group); b.select(group);
            a.script("window.chatflow.upload('" + group + "', '" + NAME + "', 'application/pdf', '"
                    + Base64.getEncoder().encodeToString(pdf) + "')");
            await(() -> a.is("document.querySelector('.pdf-thumbnail img') !== null") && b.is("document.querySelector('.pdf-thumbnail img') !== null"));
            a.select(direct); await(() -> a.is(rendered));
            BufferedImage image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream png = new ByteArrayOutputStream(); ImageIO.write(image, "png", png);
            a.script("window.chatflow.upload('" + direct + "', 'image.png', 'image/png', '"
                    + Base64.getEncoder().encodeToString(png.toByteArray()) + "')");
            await(() -> a.is("document.querySelector('.message-image-preview')?.src.startsWith('data:image/png') === true"));
            a.script("showStatus('Fichier envoyé : ' + 'document_'.repeat(80) + '.pdf', 'success')");
            assertTrue(a.is("getComputedStyle(document.getElementById('status')).overflowY === 'hidden'"));
            a.capture("pdf-notification-compacte");
            a.script("showStatus('Erreur à conserver', 'error')");
            Thread.sleep(4700);
            assertTrue(a.is("!document.getElementById('status').hidden"), "An older success timer must not hide a new error");
            a.script("document.querySelector('.notification-close').click()");
            assertTrue(a.is("document.getElementById('status').hidden"));
            a.script("showStatus('Terminé', 'success')");
            await(() -> a.is("document.getElementById('status').hidden"));
            fx(() -> { a.stage.setWidth(560); return null; });
            assertTrue(a.is("document.querySelector('.attachment-file-card').getBoundingClientRect().right <= document.body.clientWidth"));
            a.capture("pdf-fenetre-etroite");
            a.script("window.chatflow.upload('" + direct + "', 'corrompu.pdf', 'application/pdf', '"
                    + Base64.getEncoder().encodeToString("%PDF-broken".getBytes(java.nio.charset.StandardCharsets.US_ASCII)) + "')");
            await(() -> a.is("Array.from(document.querySelectorAll('.attachment-pdf-card')).some(card => card.textContent.includes('corrompu') && card.querySelector('.pdf-thumbnail').hidden && !card.querySelector('[data-download-id]').disabled)"));
            assertTrue(a.is("Array.from(document.querySelectorAll('.attachment-pdf-card')).filter(card => card.textContent.includes('corrompu')).every(card => !card.querySelector('[data-pdf-summary]').textContent.includes('pages'))"));
            a.capture("pdf-corrompu-secours");
            assertTrue(a.is("typeof IntersectionObserver === 'function'"));
            a.script("window.originalPdfBridge = window.chatflow; window.pdfRequests = []; window.chatflow = {previewPdf: id => window.pdfRequests.push(id)}; "
                    + "showMessages(selectedId, JSON.stringify(Array.from({length: 60}, (_, i) => ({id: String(9000+i), senderId: accountId, sentAt: new Date().toISOString(), "
                    + "attachment: {id: String(9000+i), filename: 'historique.pdf', contentType: 'application/pdf', byteSize: 100}}))))");
            await(() -> a.is("window.pdfRequests.length > 0"));
            assertTrue(a.is("window.pdfRequests.length < 15"), "Offscreen cards must not flood the PDF queue");
            a.script("window.chatflow = window.originalPdfBridge; delete window.originalPdfBridge");


        } finally { Platform.exit(); }
    }
}
