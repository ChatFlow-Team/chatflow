package com.chaflow.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in desktop test against the real TCP server and PostgreSQL started with Compose. */
@EnabledIfSystemProperty(named = "chatflow.uiTests", matches = "true")
class JavaFxSocketIntegrationTest {
    private static final String HOST = System.getProperty("chaflow.host", "127.0.0.1");
    private static final int PORT = Integer.getInteger("chaflow.port", 5050);
    private static final String PASSWORD = "ChatFlow123!";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static <T> T fx(Callable<T> work) throws Exception {
        FutureTask<T> future = new FutureTask<>(work);
        Platform.runLater(future);
        return future.get(5, TimeUnit.SECONDS);
    }

    private static void await(String label, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            if (condition.call()) {
                System.out.println("PASS " + label);
                return;
            }
            Thread.sleep(50);
        }
        fail(label);
    }

    private static final class Client implements AutoCloseable {
        final ChaFlowApp app = new ChaFlowApp();
        final Stage stage;
        boolean closed;

        Client(int proxyPort) throws Exception {
            stage = fx(() -> {
                System.setProperty("chaflow.port", Integer.toString(proxyPort));
                Stage window = new Stage();
                app.start(window);
                return window;
            });
            page("login");
        }

        Object script(String code) throws Exception {
            return fx(() -> ((WebView) stage.getScene().getRoot()).getEngine().executeScript(code));
        }

        boolean is(String code) throws Exception { return Boolean.TRUE.equals(script(code)); }
        void click(String id) throws Exception { script("document.getElementById('" + id + "').click()"); }
        void value(String id, String value) throws Exception {
            script("document.getElementById('" + id + "').value = " + JSON.writeValueAsString(value));
        }
        void page(String page) throws Exception {
            await(page + " chargé", () -> is("location.pathname.endsWith('/" + page + ".html') && typeof window.chatflow === 'object'"));
        }
        void register(String phone, String username, String name) throws Exception {
            click("alternate");
            page("register");
            value("phone", phone);
            value("username", username);
            value("display-name", name);
            value("password", PASSWORD);
            value("confirmation", PASSWORD);
            click("submit");
            page("messenger");
            await("identité " + name, () -> is("document.getElementById('account-name').textContent === '" + name + "'"));
        }
        void login(String phone, String password) throws Exception {
            value("phone", phone);
            value("password", password);
            script("document.getElementById('password').focus()");
            fx(() -> {
                Event.fireEvent(stage.getScene().getRoot(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
                Event.fireEvent(stage.getScene().getRoot(), new KeyEvent(KeyEvent.KEY_TYPED, "\r", "", KeyCode.UNDEFINED, false, false, false, false));
                Event.fireEvent(stage.getScene().getRoot(), new KeyEvent(KeyEvent.KEY_RELEASED, "", "", KeyCode.ENTER, false, false, false, false));
                return null;
            });
        }
        void send(String body) throws Exception {
            value("message", body);
            click("send");
            await("confirmation d’envoi " + body, () -> is("!document.getElementById('send').disabled && document.getElementById('message').value === ''"));
        }
        void contains(String body) throws Exception {
            await("historique contient " + body, () -> is("document.getElementById('messages').textContent.includes(" + JSON.writeValueAsString(body) + ")"));
        }
        void select(String name) throws Exception {
            await("conversation disponible " + name, () -> is("Array.from(document.querySelectorAll('.conversation-row')).some(b => b.textContent.includes('" + name + "'))"));
            script("Array.from(document.querySelectorAll('.conversation-row')).find(b => b.textContent.includes('" + name + "')).click()");
            await("discussion " + name, () -> is("document.getElementById('contact-name').textContent === '" + name + "'"));
        }
        void upload(String name, String content) throws Exception {
            // JavaFX 21 WebKit lacks DataTransfer.items: provide a selected File while keeping
            // the production change handler and real asynchronous FileReader path.
            script("(() => { const file = new File([" + JSON.writeValueAsString(content) + "], "
                    + JSON.writeValueAsString(name) + ", {type: 'text/plain'}); "
                    + "const input = document.getElementById('attachment'); "
                    + "Object.defineProperty(input, 'files', {configurable: true, value: [file]}); "
                    + "input.dispatchEvent(new Event('change', {bubbles: true})); "
                    // Picking only stages the file; an accepted one is sent by the Send button.
                    + "if (!document.getElementById('staged-file').hidden) document.getElementById('send').click(); })()");
        }
        void capture(String name) throws Exception {
            String output = System.getProperty("chatflow.captures");
            if (output == null) return;
            Thread.sleep(150);
            fx(() -> {
                var image = stage.getScene().getRoot().snapshot(null, null);
                BufferedImage png = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < png.getHeight(); y++) for (int x = 0; x < png.getWidth(); x++) {
                    png.setRGB(x, y, image.getPixelReader().getArgb(x, y));
                }
                Files.createDirectories(Path.of(output));
                ImageIO.write(png, "png", Path.of(output, name + ".png").toFile());
                return null;
            });
        }
        @Override public void close() throws Exception {
            if (closed) return;
            closed = true;
            fx(() -> { app.stop(); stage.close(); return null; });
        }
    }

    /** Forwards to the real server and injects one client's network failures independently. */
    private static final class Proxy implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0);
        final Set<Socket> connections = ConcurrentHashMap.newKeySet();
        final Set<Socket> eventPeers = ConcurrentHashMap.newKeySet();
        final ExecutorService workers = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "scrum53-network-proxy");
            thread.setDaemon(true);
            return thread;
        });
        volatile boolean dropUploadConfirmation;
        volatile boolean truncateDownload;
        volatile String failCommand = "";
        volatile String holdCommand = "";
        volatile String token;
        volatile CompletableFuture<Void> blocked = new CompletableFuture<>();
        volatile CompletableFuture<Void> cancelled = new CompletableFuture<>();

        Proxy() throws IOException {
            workers.execute(() -> {
                try {
                    while (!server.isClosed()) {
                        Socket peer = server.accept();
                        connections.add(peer);
                        workers.execute(() -> forward(peer));
                    }
                } catch (IOException ignored) { }
            });
        }
        int port() { return server.getLocalPort(); }
        void hold(String command) {
            blocked = new CompletableFuture<>();
            cancelled = new CompletableFuture<>();
            holdCommand = command;
        }
        void forward(Socket peer) {
            try (peer) {
                BufferedReader incoming = new BufferedReader(new InputStreamReader(peer.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter outgoing = new PrintWriter(new OutputStreamWriter(peer.getOutputStream(), StandardCharsets.UTF_8), true);
                String request = incoming.readLine();
                if (request == null) return;
                String command = request.split("\t", 2)[0];
                if (command.equals(failCommand)) return;
                if (command.equals(holdCommand)) {
                    blocked.complete(null);
                    incoming.read();
                    cancelled.complete(null);
                    return;
                }
                try (Socket backend = new Socket(HOST, PORT)) {
                    connections.add(backend);
                    try {
                        BufferedReader response = new BufferedReader(new InputStreamReader(backend.getInputStream(), StandardCharsets.UTF_8));
                        PrintWriter upstream = new PrintWriter(new OutputStreamWriter(backend.getOutputStream(), StandardCharsets.UTF_8), true);
                        upstream.println(request);
                        String first = response.readLine();
                        if (first == null) return;
                        if ((command.equals("REGISTER") || command.equals("LOGIN")) && first.startsWith("OK\t")) {
                            token = JSON.readTree(Base64.getUrlDecoder().decode(first.substring(3))).get("token").asText();
                        }
                        if (command.equals("UPLOAD_ATTACHMENT") && dropUploadConfirmation) return;
                        if (command.equals("DOWNLOAD_ATTACHMENT") && truncateDownload) {
                            outgoing.print(first.substring(0, Math.max(1, first.length() / 2)));
                            outgoing.flush();
                            return;
                        }
                        outgoing.println(first);
                        if (command.equals("EVENTS")) {
                            eventPeers.add(peer);
                            workers.execute(() -> {
                                try { incoming.read(); } catch (IOException ignored) { }
                                finally { closeSocket(backend); }
                            });
                            String line;
                            while ((line = response.readLine()) != null) outgoing.println(line);
                        }
                    } finally { connections.remove(backend); }
                }
            } catch (IOException ignored) {
            } finally {
                connections.remove(peer);
                eventPeers.remove(peer);
            }
        }
        void dropEvents() { eventPeers.forEach(JavaFxSocketIntegrationTest::closeSocket); }
        @Override public void close() throws IOException {
            server.close();
            connections.forEach(JavaFxSocketIntegrationTest::closeSocket);
            workers.shutdownNow();
        }
    }
    private static void closeSocket(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    @BeforeAll
    static void startJavaFx() {
        Platform.startup(() -> Platform.setImplicitExit(false));
    }

    @AfterAll
    static void stopJavaFx() {
        Platform.exit();
    }

    @Test
    void openConversationUpdatesCallButtonsWhenPeerLogsOutAndBackIn() throws Exception {
        String digits = Long.toString(System.currentTimeMillis()).substring(5);
        String phoneBob = "+21272" + digits;
        try (Client alice = new Client(PORT); Client bob = new Client(PORT)) {
            alice.register("+21271" + digits, "presence_a_" + digits, "Alice Presence");
            bob.register(phoneBob, "presence_b_" + digits, "Bob Presence");
            alice.value("search", "presence_b_" + digits);
            alice.script("document.querySelector('#search-form button').click()");
            await("Bob trouvé", () -> alice.is("document.getElementById('search-results').textContent.includes('Bob Presence')"));
            alice.script("document.querySelector('#search-results button').click()");
            await("appels disponibles dans la conversation ouverte", () -> alice.is(
                    "document.getElementById('contact-name').textContent === 'Bob Presence' && "
                    + "!document.getElementById('audio-call').disabled && !document.getElementById('video-call').disabled"));
            alice.value("message", "Brouillon conservé");

            bob.click("logout");
            bob.page("login");
            await("Bob hors ligne et boutons désactivés sans quitter la conversation", () -> alice.is(
                    "document.getElementById('contact-name').textContent === 'Bob Presence' && "
                    + "document.getElementById('contact-detail').textContent === 'Hors ligne' && "
                    + "document.getElementById('audio-call').disabled && document.getElementById('video-call').disabled"));

            bob.login(phoneBob, PASSWORD);
            await("accueil de Bob après reconnexion", () -> bob.is("!document.getElementById('welcome').hidden"));
            bob.click("open-messenger");
            bob.page("messenger");
            await("boutons réactivés et brouillon conservé", () -> alice.is(
                    "document.getElementById('contact-name').textContent === 'Bob Presence' && "
                    + "!document.getElementById('audio-call').disabled && !document.getElementById('video-call').disabled && "
                    + "document.getElementById('message').value === 'Brouillon conservé'"));
        }
    }

    @Test
    void twoJavaFxClientsUseRealServerAndReleaseResourcesThroughFailures() throws Exception {
        String suffix = Long.toString(System.currentTimeMillis());
        String digits = suffix.substring(suffix.length() - 8);
        String phoneA = "+21271" + digits;
        String phoneB = "+21272" + digits;
        String userA = "scrum53_a_" + digits;
        String userB = "scrum53_b_" + digits;
        try (Proxy proxyA = new Proxy(); Proxy proxyB = new Proxy();
             SocketClient direct = new SocketClient(HOST, PORT);
             Client a = new Client(proxyA.port()); Client b = new Client(proxyB.port())) {
            a.click("submit");
            await("validation connexion vide", () -> a.is("!document.getElementById('error').hidden"));
            a.register(phoneA, userA, "Alice SCRUM53");
            b.register(phoneB, userB, "Bob SCRUM53");
            b.click("logout");
            b.page("login");
            proxyB.failCommand = "LOGIN";
            b.login(phoneB, PASSWORD);
            await("erreur réseau de connexion affichée", () -> b.is("!document.getElementById('submit').disabled && !document.getElementById('error').hidden"));
            proxyB.failCommand = "";
            b.login(phoneB, "incorrect");
            await("mauvais mot de passe affiché", () -> b.is("document.getElementById('error').textContent.includes('incorrect')"));
            proxyB.failCommand = "CONVERSATIONS";
            b.login(phoneB, PASSWORD);
            await("accueil après LOGIN au clavier", () -> b.is("!document.getElementById('welcome').hidden"));
            await("erreur de chargement à l’accueil affichée", () -> b.is("document.getElementById('conversation-summary').textContent.includes('impossible')"));
            proxyB.failCommand = "";
            b.click("open-messenger");
            b.page("messenger");

            a.value("search", userB);
            a.script("document.querySelector('#search-form button').click()");
            await("recherche du correspondant réel", () -> a.is("document.getElementById('search-results').textContent.includes('Bob SCRUM53')"));
            a.script("document.querySelector('#search-results button').click()");
            await("ouverture de discussion", () -> a.is("document.getElementById('contact-name').textContent === 'Bob SCRUM53'"));
            await("deux écoutes actives", () -> proxyA.eventPeers.size() == 1 && proxyB.eventPeers.size() == 1);
            a.send("Bonjour Bob " + digits);
            b.contains("Bonjour Bob " + digits);
            b.send("Réponse Alice " + digits);
            a.contains("Réponse Alice " + digits);
            a.capture("scrum53-client-alice");
            b.capture("scrum53-client-bob");

            // Create a second conversation using a controlled third fixture, while only two UIs run.
            var third = direct.register("+21273" + digits, "scrum53_c_" + digits, "Contact SCRUM53", PASSWORD);
            assertTrue(third.successful(), third.message());
            try {
                long bobId = ((Number) direct.search(third.token(), userB).getFirst().get("id")).longValue();
                long otherChat = direct.openDirect(third.token(), bobId);
                direct.sendMessage(third.token(), otherChat, "Autre historique " + digits);
                await("seconde conversation reçue", () -> b.is("document.getElementById('conversations').textContent.includes('Contact SCRUM53')"));
                b.select("Contact SCRUM53");
                b.contains("Autre historique " + digits);
                direct.sendMessage(proxyA.token, ((Number) direct.conversations(proxyA.token).getFirst().get("id")).longValue(), "Pendant navigation " + digits);
                await("message dans la liste pendant navigation", () -> b.is("document.getElementById('conversations').textContent.includes('Pendant navigation')"));
                assertFalse(b.is("document.getElementById('messages').textContent.includes('Pendant navigation')"));
                b.select("Alice SCRUM53");
                b.contains("Pendant navigation " + digits);
            } finally { direct.logout(third.token()); }

            proxyB.failCommand = "SEND_MESSAGE";
            b.value("message", "Brouillon conservé");
            b.click("send");
            await("erreur réseau et réactivation Envoyer", () -> b.is("!document.getElementById('send').disabled && !document.getElementById('status').hidden && document.getElementById('message').value === 'Brouillon conservé'"));
            proxyB.failCommand = "";
            b.capture("scrum53-erreur-envoi");

            a.upload("refused.exe", "invalid attachment");
            await("type de pièce jointe refusé et bouton réactivé", () -> a.is("!document.getElementById('attach').disabled && document.getElementById('status').textContent.includes('Unsupported format')"));
            a.upload("attachment.txt", "Pièce jointe SCRUM105");
            await("envoi pièce jointe réussi", () -> a.is("!document.getElementById('attach').disabled && document.getElementById('status').textContent.includes('Fichier envoyé')"));
            await("pièce jointe reçue dans le second client", () -> b.is("document.querySelector('button[data-download-id]') !== null"));
            String blobId = b.script("document.querySelector('button[data-download-id]').dataset.downloadId").toString();
            proxyB.truncateDownload = true;
            b.script("document.querySelector('button[data-download-id]').click()");
            await("téléchargement tronqué et bouton réactivé", () -> b.is("!document.querySelector('button[data-download-id]').disabled && document.getElementById('status').textContent.includes('incomplètes')"));
            b.capture("scrum105-telechargement-interrompu");
            proxyB.truncateDownload = false;
            assertArrayEquals("Pièce jointe SCRUM105".getBytes(StandardCharsets.UTF_8), Base64.getDecoder().decode(
                    direct.downloadAttachment(proxyB.token, Long.parseLong(blobId)).get("data").toString()));
            b.script("window.chatflow.downloadAttachment('9223372036854775807')");
            await("pièce jointe introuvable affichée", () -> b.is("document.getElementById('status').textContent.includes('introuvable')"));
            b.capture("scrum105-fichier-introuvable");
            proxyA.dropUploadConfirmation = true;
            a.upload("unconfirmed.txt", "Accusé de réception perdu SCRUM105");
            await("envoi non confirmé expliqué", () -> a.is("!document.getElementById('attach').disabled && document.getElementById('status').textContent.includes('Envoi non confirmé')"));
            await("envoi effectivement reçu malgré confirmation perdue", () -> b.is("document.getElementById('messages').textContent.includes('unconfirmed.txt')"));
            a.capture("scrum105-envoi-non-confirme");
            proxyA.dropUploadConfirmation = false;
            long unconfirmedCount = direct.messages(proxyA.token,
                    ((Number) direct.conversations(proxyA.token).getFirst().get("id")).longValue()).stream()
                    .filter(row -> "unconfirmed.txt".equals(row.get("content"))).count();
            assertEquals(1, unconfirmedCount, "The UI must never retry an unconfirmed upload automatically");
            a.upload("retry.txt", "Nouvel envoi après erreur SCRUM105");
            await("nouvel envoi possible après erreur", () -> a.is("!document.getElementById('attach').disabled && document.getElementById('status').textContent.includes('Fichier envoyé')"));

            proxyB.hold("MESSAGES");
            b.select("Alice SCRUM53");
            proxyB.blocked.get(3, TimeUnit.SECONDS);
            assertTimeout(Duration.ofSeconds(2), () -> assertTrue(b.is("document.getElementById('logout').disabled === false")));
            String previousB = proxyB.token;
            long beforeLogout = System.nanoTime();
            b.click("logout");
            b.page("login");
            assertTrue(Duration.ofNanos(System.nanoTime() - beforeLogout).toSeconds() < 5);
            proxyB.cancelled.get(2, TimeUnit.SECONDS);
            assertThrows(IOException.class, () -> direct.conversations(previousB));
            await("écoute fermée à la déconnexion", proxyB.eventPeers::isEmpty);
            proxyB.holdCommand = "";
            b.login(phoneB, PASSWORD);
            await("reconnexion", () -> b.is("!document.getElementById('welcome').hidden"));
            b.click("open-messenger");
            b.page("messenger");
            b.select("Alice SCRUM53");
            b.contains("Réponse Alice " + digits);

            proxyA.dropEvents();
            await("perte temps réel visible", () -> a.is("!document.getElementById('live-status').hidden"));
            a.value("search", "x");
            a.script("document.querySelector('#search-form button').click()");
            assertTrue(a.is("!document.getElementById('live-status').hidden"));
            a.capture("scrum53-coupure-temps-reel");
            a.click("logout");
            a.page("login");
            a.login(phoneA, PASSWORD);
            await("nouvelle session après coupure", () -> a.is("!document.getElementById('welcome').hidden"));
            a.click("open-messenger");
            a.page("messenger");
            a.contains("Réponse Alice " + digits);

            proxyA.hold("MESSAGES");
            a.select("Bob SCRUM53");
            proxyA.blocked.get(3, TimeUnit.SECONDS);
            String previousA = proxyA.token;
            a.close();
            proxyA.cancelled.get(2, TimeUnit.SECONDS);
            await("session révoquée à la fermeture", () -> {
                try { direct.conversations(previousA); return false; }
                catch (IOException expected) { return true; }
            });
            b.send("Bob reste connecté " + digits);
            b.contains("Bob reste connecté " + digits);

            proxyB.failCommand = "LOGOUT";
            String unconfirmedToken = proxyB.token;
            b.click("logout");
            b.page("login");
            await("échec LOGOUT expliqué après fermeture locale", () -> b.is("document.getElementById('error').textContent.includes('confirmée')"));
            b.capture("scrum53-erreur-deconnexion");
            direct.logout(unconfirmedToken);
        }
        await("aucun thread réseau client restant", () -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.isAlive() && (thread.getName().equals("chatflow-network")
                        || thread.getName().equals("chaflow-realtime-events") || thread.getName().equals("chatflow-disconnect"))));
    }
}
