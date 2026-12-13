package com.chaflow.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class SocketClientTest {
    private static String frame(String type, String value) {
        return type + "\t" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static BufferedReader reader(Socket peer) throws IOException {
        return new BufferedReader(new InputStreamReader(peer.getInputStream(), StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(Socket peer) throws IOException {
        return new PrintWriter(new OutputStreamWriter(peer.getOutputStream(), StandardCharsets.UTF_8), true);
    }

    @Test
    void logoutFailureIsReturnedToCaller() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<String> result = CompletableFuture.supplyAsync(() -> {
                IOException error = assertThrows(IOException.class, () -> client.logout("session"));
                return error.getMessage();
            });
            try (Socket peer = server.accept()) {
                assertTrue(reader(peer).readLine().startsWith("LOGOUT\t"));
                writer(peer).println(frame("ERROR", "Session expired. Please sign in again."));
            }
            assertEquals("Session expired. Please sign in again.", result.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void closeCancelsARequestWithoutWaitingForTheReadTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<IOException> result = CompletableFuture.supplyAsync(() ->
                    assertThrows(IOException.class, () -> client.messages("session", 1)));
            try (Socket peer = server.accept()) {
                BufferedReader input = reader(peer);
                assertTrue(input.readLine().startsWith("MESSAGES\t"));
                client.close();
                assertNotNull(result.get(2, TimeUnit.SECONDS));
                peer.setSoTimeout(2000);
                assertNull(input.readLine());
                assertThrows(IOException.class, () -> client.conversations("session"));
            }
        }
    }

    @Test
    void closeStopsEventListenerAndSuppressesIntentionalDisconnectErrors() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CountDownLatch received = new CountDownLatch(1);
            CompletableFuture<Exception> error = new CompletableFuture<>();
            client.listenEvents("session", event -> received.countDown(), error::complete);
            try (Socket peer = server.accept()) {
                BufferedReader input = reader(peer);
                assertTrue(input.readLine().startsWith("EVENTS\t"));
                PrintWriter output = writer(peer);
                output.println(frame("OK", "{}"));
                output.println(frame("EVENT", "{\"event\":\"CONNECTED\"}"));
                assertTrue(received.await(2, TimeUnit.SECONDS));
                client.close();
                peer.setSoTimeout(2000);
                assertNull(input.readLine());
                assertFalse(error.isDone());
            }
        }
    }

    @Test
    void closeAlsoInterruptsAnUnansweredEventHandshake() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<Exception> error = new CompletableFuture<>();
            client.listenEvents("session", event -> fail("Unexpected event"), error::complete);
            try (Socket peer = server.accept()) {
                BufferedReader input = reader(peer);
                assertNotNull(input.readLine());
                client.close();
                peer.setSoTimeout(2000);
                assertNull(input.readLine());
                assertFalse(error.isDone());
            }
        }
    }

    @Test
    void unplannedEventDisconnectIsReported() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<Exception> error = new CompletableFuture<>();
            client.listenEvents("session", event -> {}, error::complete);
            try (Socket peer = server.accept()) {
                assertNotNull(reader(peer).readLine());
                writer(peer).println(frame("OK", "{}"));
            }
            assertTrue(error.get(2, TimeUnit.SECONDS).getMessage().contains("closed"));
        }
    }

    @Test
    void malformedResponseIsACommunicationError() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<IOException> result = CompletableFuture.supplyAsync(() ->
                    assertThrows(IOException.class, () -> client.sendMessage("session", 1, "hello")));
            try (Socket peer = server.accept()) {
                assertNotNull(reader(peer).readLine());
                writer(peer).println("OK\t!invalid-base64!");
            }
            assertEquals("Unexpected server response.", result.get(2, TimeUnit.SECONDS).getMessage());
        }
    }

    @Test
    void unansweredLogoutTimesOut() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            CompletableFuture<IOException> result = CompletableFuture.supplyAsync(() ->
                    assertThrows(IOException.class, () -> client.logout("session")));
            try (Socket peer = server.accept()) {
                assertNotNull(reader(peer).readLine());
                assertInstanceOf(java.net.SocketTimeoutException.class, result.get(6, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void multilineUnicodeMessageKeepsTheExistingProtocolFrame() throws Exception {
        try (ServerSocket server = new ServerSocket(0);
             SocketClient client = new SocketClient("127.0.0.1", server.getLocalPort())) {
            String body = "Bonjour à tous\n<b>texte</b>\tfin";
            CompletableFuture<?> result = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.sendMessage("session", 42, body);
                } catch (IOException error) {
                    throw new RuntimeException(error);
                }
            });
            try (Socket peer = server.accept()) {
                String[] parts = reader(peer).readLine().split("\t");
                assertEquals(4, parts.length);
                assertEquals("SEND_MESSAGE", parts[0]);
                assertEquals(body, new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8));
                writer(peer).println(frame("OK", "{\"id\":1}"));
            }
            assertNotNull(result.get(2, TimeUnit.SECONDS));
        }
    }
}
