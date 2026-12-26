package com.chaflow.client;

import com.chaflow.client.service.SocketService;
import com.chaflow.client.service.CallSignalBuffer;
import com.chaflow.shared.SocketFrames;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.*;

class CallSocketIntegrationTest {
    @TempDir static Path directory;
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static final PGSimpleDataSource DB = new PGSimpleDataSource();
    private static final AtomicInteger ACCOUNT_NUMBER = new AtomicInteger();
    private static Process server;
    private static int port;

    @BeforeAll static void start() throws Exception {
        POSTGRES.start();
        DB.setUrl(POSTGRES.getJdbcUrl());
        DB.setUser(POSTGRES.getUsername());
        DB.setPassword(POSTGRES.getPassword());
        try (ServerSocket free = new ServerSocket(0)) { port = free.getLocalPort(); }
        Path storage = directory.resolve("storage");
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
    }

    @AfterAll static void stop() throws Exception {
        try {
            if (server != null) {
                server.destroy();
                if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly();
            }
        } finally {
            POSTGRES.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUDIO", "VIDEO"})
    void startReturnsRingingAndNotifiesOnlyTheReceiver(String type) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer(); Peer observer = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            var started = alice.service.startCall(alice.token(), bob.id(), type);
            assertTrue(((Number) started.get("callId")).longValue() > 0);
            assertEquals(alice.id(), ((Number) started.get("callerId")).longValue());
            assertEquals(bob.id(), ((Number) started.get("receiverId")).longValue());
            assertEquals(type, started.get("type"));
            assertEquals("RINGING", started.get("status"));
            assertEquals(Map.of("event", "CALL_INCOMING", "data", started), bob.nextEvent());

            assertThrows(SocketClient.ServerException.class,
                    () -> alice.service.startCall(alice.token(), bob.id(), type));
            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.startCall(observer.token(), alice.id(), type));
            assertNull(alice.events.poll(300, TimeUnit.MILLISECONDS));
            assertNull(observer.events.poll(300, TimeUnit.MILLISECONDS));
            assertNull(bob.events.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    @Test void receiverAcceptsAndOnlyCallerGetsAcceptedEvent() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();

            assertThrows(SocketClient.ServerException.class, () -> alice.service.acceptCall(alice.token(), callId));

            var accepted = bob.service.acceptCall(bob.token(), callId);
            var expected = new java.util.HashMap<>(ringing);
            expected.put("status", "ACCEPTED");
            assertEquals(expected, accepted);
            assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());

            assertThrows(SocketClient.ServerException.class, () -> bob.service.acceptCall(bob.token(), callId));
            assertThrows(SocketClient.ServerException.class, () -> bob.service.rejectCall(bob.token(), callId));
            assertNull(alice.events.poll(300, TimeUnit.MILLISECONDS));
            assertNull(bob.events.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    @Test void receiverRejectsAndCallerCanStartANewCall() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "VIDEO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();

            assertThrows(SocketClient.ServerException.class, () -> alice.service.rejectCall(alice.token(), callId));

            var rejected = bob.service.rejectCall(bob.token(), callId);
            var expected = new java.util.HashMap<>(ringing);
            expected.put("status", "REJECTED");
            assertEquals(expected, rejected);
            assertEquals(Map.of("event", "CALL_REJECTED", "data", rejected), alice.nextEvent());

            assertThrows(SocketClient.ServerException.class, () -> bob.service.rejectCall(bob.token(), callId));
            assertThrows(SocketClient.ServerException.class, () -> bob.service.acceptCall(bob.token(), callId));
            assertNull(alice.events.poll(300, TimeUnit.MILLISECONDS));

            var next = alice.service.startCall(alice.token(), bob.id(), "VIDEO");
            assertNotEquals(ringing.get("callId"), next.get("callId"));
            assertEquals("RINGING", next.get("status"));
            assertEquals(Map.of("event", "CALL_INCOMING", "data", next), bob.nextEvent());
        }
    }

    @ParameterizedTest(name = "{0} termine un appel {1} et obtient {2}")
    @CsvSource({
            "appelant, ACCEPTED, ENDED",
            "destinataire, ACCEPTED, ENDED",
            "appelant, RINGING, MISSED",
            "destinataire, RINGING, MISSED"
    })
    void eitherParticipantCanEndTheCall(String endingRole, String initialStatus, String finalStatus) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();

            if ("ACCEPTED".equals(initialStatus)) {
                var accepted = bob.service.acceptCall(bob.token(), callId);
                assertEquals("ACCEPTED", accepted.get("status"));
                assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
            }

            Peer ending = "appelant".equals(endingRole) ? alice : bob;
            Peer other = ending == alice ? bob : alice;
            var ended = ending.service.endCall(ending.token(), callId);
            var expected = new java.util.HashMap<>(ringing);
            expected.put("status", finalStatus);
            assertEquals(expected, ended);

            var event = Map.of("event", "CALL_ENDED", "data", ended);
            assertEquals(event, alice.nextEvent());
            assertEquals(event, bob.nextEvent());

            assertThrows(SocketClient.ServerException.class, () -> other.service.endCall(other.token(), callId));
            assertEquals(0, activeCalls(alice.id()));

            var next = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertNotEquals(callId, ((Number) next.get("callId")).longValue());
            assertEquals("RINGING", next.get("status"));
            assertEquals(Map.of("event", "CALL_INCOMING", "data", next), bob.nextEvent());
            assertNull(alice.events.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    @ParameterizedTest(name = "Cycle complet d’un appel {0}")
    @ValueSource(strings = {"AUDIO", "VIDEO"})
    void twoPeersCompleteACallAndCanCallAgain(String type) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), type);
            assertEquals("RINGING", ringing.get("status"));
            assertEquals(type, ringing.get("type"));
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();
            String offer = "v=0\r\ns=Offre de test\r\na=sendrecv\r\n";
            assertThrows(SocketClient.ServerException.class,
                    () -> alice.service.signalCall(alice.token(), callId, "OFFER", offer));

            var accepted = bob.service.acceptCall(bob.token(), callId);
            assertEquals("ACCEPTED", accepted.get("status"));
            assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());

            assertRelayed(alice, bob, callId, "OFFER", offer);
            assertRelayed(bob, alice, callId, "ANSWER", "v=0\r\ns=Réponse de test\r\na=sendrecv\r\n");
            assertRelayed(alice, bob, callId, "ICE_CANDIDATE",
                    "{\"candidate\":\"candidate:1 1 UDP 2122260223 192.0.2.1 5000 typ host\",\"sdpMid\":\"0\"}");
            assertRelayed(bob, alice, callId, "ICE_CANDIDATE",
                    "{\"candidate\":\"candidate:2 1 UDP 2122260223 192.0.2.2 5001 typ host\",\"sdpMid\":\"0\"}");

            assertThrows(SocketClient.ServerException.class,
                    () -> alice.service.signalCall(alice.token(), callId, "UNKNOWN", offer));
            var ended = alice.service.endCall(alice.token(), callId);
            assertEquals("ENDED", ended.get("status"));
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), alice.nextEvent());
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), bob.nextEvent());
            assertThrows(SocketClient.ServerException.class,
                    () -> bob.service.signalCall(bob.token(), callId, "ANSWER", offer));
            assertEquals(0, activeCalls(alice.id()));

            var returnCall = bob.service.startCall(bob.token(), alice.id(), type);
            long returnCallId = ((Number) returnCall.get("callId")).longValue();
            assertNotEquals(callId, returnCallId);
            assertEquals("RINGING", returnCall.get("status"));
            assertEquals(Map.of("event", "CALL_INCOMING", "data", returnCall), alice.nextEvent());
            var rejected = alice.service.rejectCall(alice.token(), returnCallId);
            assertEquals("REJECTED", rejected.get("status"));
            assertEquals(Map.of("event", "CALL_REJECTED", "data", rejected), bob.nextEvent());
            assertEquals(0, activeCalls(bob.id()));
            assertNull(alice.events.poll(300, TimeUnit.MILLISECONDS));
            assertNull(bob.events.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    private static void assertRelayed(Peer sender, Peer receiver, long callId, String type, String payload)
            throws Exception {
        assertEquals(Map.of("sent", true), sender.service.signalCall(sender.token(), callId, type, payload));
        var event = receiver.nextEvent();
        assertEquals("CALL_SIGNAL", event.get("event"));
        var data = assertInstanceOf(Map.class, event.get("data"));
        assertEquals(callId, assertInstanceOf(Number.class, data.get("callId")).longValue());
        assertEquals(sender.id(), assertInstanceOf(Number.class, data.get("fromUserId")).longValue());
        assertEquals(type, data.get("signalType"));
        assertEquals(payload, data.get("payload"));
    }

    @Test void callEventsAndActionsAreRestrictedToTheParticipants() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer(); Peer observer = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            long observerConversation = alice.service.openDirect(alice.token(), observer.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();

            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.acceptCall(observer.token(), callId));
            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.rejectCall(observer.token(), callId));
            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.endCall(observer.token(), callId));

            var accepted = bob.service.acceptCall(bob.token(), callId);
            assertEquals("ACCEPTED", accepted.get("status"));
            assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());

            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.signalCall(observer.token(), callId, "OFFER", "v=0\r\n"));
            assertThrows(SocketClient.ServerException.class,
                    () -> observer.service.endCall(observer.token(), callId));
            assertRelayed(alice, bob, callId, "OFFER", "v=0\r\n");

            var ended = bob.service.endCall(bob.token(), callId);
            assertEquals("ENDED", ended.get("status"));
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), alice.nextEvent());
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), bob.nextEvent());

            var next = alice.service.startCall(alice.token(), bob.id(), "VIDEO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", next), bob.nextEvent());
            var rejected = bob.service.rejectCall(bob.token(), ((Number) next.get("callId")).longValue());
            assertEquals("REJECTED", rejected.get("status"));
            assertEquals(Map.of("event", "CALL_REJECTED", "data", rejected), alice.nextEvent());

            // A regular message proves that the observer's event channel stayed live.
            // All preceding call events were published synchronously before this request.
            alice.service.sendMessage(alice.token(), observerConversation, "Contrôle du canal du tiers");
            var observerEvent = observer.nextEvent();
            assertEquals("MESSAGE_RECEIVED", observerEvent.get("event"));
            var data = assertInstanceOf(Map.class, observerEvent.get("data"));
            assertEquals(observerConversation, assertInstanceOf(Number.class, data.get("conversationId")).longValue());
        }
    }

    private enum Unauthenticated {
        ABSENT_FIELD, NULL_TOKEN, EMPTY_TOKEN, INVALID_TOKEN, REVOKED_TOKEN;

        String token(Peer revoked) {
            return switch (this) {
                case ABSENT_FIELD, NULL_TOKEN -> null;
                case EMPTY_TOKEN -> "";
                case INVALID_TOKEN -> "invalid-test-token";
                case REVOKED_TOKEN -> revoked.token();
            };
        }
    }

    @ParameterizedTest(name = "Création refusée : {0}")
    @EnumSource(Unauthenticated.class)
    void unauthenticatedStartDoesNotCreateACall(Unauthenticated authentication) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer(); Peer revoked = new Peer(false)) {
            long conversation = alice.service.openDirect(alice.token(), bob.id());
            revoked.service.openDirect(revoked.token(), bob.id());
            // Await the explicit LOGOUT response before reusing the revoked token.
            revoked.service.logout(revoked.token());
            long before = callCount();
            assertAuthenticationRefused(authentication, revoked, alice, "CALL_START", bob.id());
            assertEquals(before, callCount(), "Une création refusée ne doit insérer aucun appel.");
            assertEquals(0, activeCalls(alice.id()));
            assertEquals(0, activeCalls(revoked.id()));
            assertEventChannelsUnchanged(alice, bob, conversation);
            assertLegitimateCallStillWorks(alice, bob);
        }
    }

    private static Stream<Arguments> unauthenticatedActions() {
        return Stream.of(Unauthenticated.values()).flatMap(authentication -> Stream.of(
                Arguments.of(authentication, "CALL_ACCEPT", "RINGING"),
                Arguments.of(authentication, "CALL_REJECT", "RINGING"),
                Arguments.of(authentication, "CALL_END", "RINGING"),
                Arguments.of(authentication, "CALL_END", "ACCEPTED"),
                Arguments.of(authentication, "CALL_SIGNAL", "RINGING"),
                Arguments.of(authentication, "CALL_SIGNAL", "ACCEPTED")));
    }

    @ParameterizedTest(name = "{1} refusé en état {2} : {0}")
    @MethodSource("unauthenticatedActions")
    void unauthenticatedActionPreservesCallAndDoesNotNotifyParticipants(
            Unauthenticated authentication, String action, String status) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer(); Peer revoked = new Peer(false)) {
            long conversation = alice.service.openDirect(alice.token(), bob.id());
            revoked.service.logout(revoked.token());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();
            if ("ACCEPTED".equals(status)) {
                var accepted = bob.service.acceptCall(bob.token(), callId);
                assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
            }
            List<Object> before = callSnapshot(callId);
            long count = callCount();
            assertAuthenticationRefused(authentication, revoked, bob, action, callId);
            assertTrue(before.equals(callSnapshot(callId)),
                    "Une requête refusée ne doit modifier aucun champ de l'appel.");
            assertEquals(count, callCount());
            assertEventChannelsUnchanged(alice, bob, conversation);

            if ("RINGING".equals(status)) {
                var accepted = bob.service.acceptCall(bob.token(), callId);
                assertEquals("ACCEPTED", accepted.get("status"));
                assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
            }
            assertRelayed(alice, bob, callId, "OFFER", "v=0\r\n");
            assertRelayed(bob, alice, callId, "ANSWER", "v=0\r\n");
            var ended = alice.service.endCall(alice.token(), callId);
            assertEquals("ENDED", ended.get("status"));
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), alice.nextEvent());
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), bob.nextEvent());
            assertEquals(0, activeCalls(alice.id()));
            assertLegitimateCallStillWorks(alice, bob);
        }
    }

    private static void assertAuthenticationRefused(Unauthenticated authentication, Peer revoked,
                                                     Peer requester, String action, long target) throws Exception {
        if (authentication == Unauthenticated.ABSENT_FIELD) {
            // SocketClient encodes null as an empty field. Omit the field entirely here
            // to exercise the server's missing-authentication branch as well.
            try (Socket socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(5000);
                socket.getOutputStream().write((action + "\n").getBytes(StandardCharsets.UTF_8));
                var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                String response = SocketFrames.read(reader);
                assertNotNull(response, "Le serveur doit répondre explicitement.");
                String[] fields = response.split("\\t", -1);
                assertEquals(2, fields.length);
                assertEquals("ERROR", fields[0]);
                assertTrue("Authentication required.".equals(new String(
                        Base64.getUrlDecoder().decode(fields[1]), StandardCharsets.UTF_8)),
                        "Le refus doit être un refus d'authentification explicite.");
            }
            return;
        }
        String token = authentication.token(revoked);
        var refused = assertThrows(SocketClient.ServerException.class, () -> {
            switch (action) {
                case "CALL_START" -> requester.service.startCall(token, target, "AUDIO");
                case "CALL_ACCEPT" -> requester.service.acceptCall(token, target);
                case "CALL_REJECT" -> requester.service.rejectCall(token, target);
                case "CALL_END" -> requester.service.endCall(token, target);
                case "CALL_SIGNAL" -> requester.service.signalCall(token, target, "OFFER", "v=0\r\n");
                default -> throw new AssertionError("Action de test inconnue.");
            }
        });
        // Do not include the server response (or credentials) in assertion diagnostics.
        assertTrue("Session expired. Please sign in again.".equals(refused.getMessage()),
                "Le serveur doit refuser explicitement la session, sans erreur réseau.");
    }

    private static void assertEventChannelsUnchanged(Peer alice, Peer bob, long conversation) throws Exception {
        // Publishing is synchronous on the server. This subsequent event is a FIFO
        // barrier on both live channels: any forbidden call event would arrive first.
        alice.service.sendMessage(alice.token(), conversation, "Témoin après refus d'authentification");
        bob.service.sendMessage(bob.token(), conversation, "Témoin après refus d'authentification");
        for (Peer participant : List.of(alice, bob)) {
            var event = participant.nextEvent();
            assertEquals("MESSAGE_RECEIVED", event.get("event"));
            var data = assertInstanceOf(Map.class, event.get("data"));
            assertEquals(conversation, assertInstanceOf(Number.class, data.get("conversationId")).longValue());
            var message = assertInstanceOf(Map.class, data.get("message"));
            assertEquals("Témoin après refus d'authentification", message.get("content"));
        }
    }

    private static void assertLegitimateCallStillWorks(Peer alice, Peer bob) throws Exception {
        var ringing = alice.service.startCall(alice.token(), bob.id(), "VIDEO");
        assertEquals("RINGING", ringing.get("status"));
        assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
        long callId = ((Number) ringing.get("callId")).longValue();
        var accepted = bob.service.acceptCall(bob.token(), callId);
        assertEquals("ACCEPTED", accepted.get("status"));
        assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
        assertRelayed(alice, bob, callId, "OFFER", "v=0\r\n");
        assertRelayed(bob, alice, callId, "ANSWER", "v=0\r\n");
        var ended = bob.service.endCall(bob.token(), callId);
        assertEquals("ENDED", ended.get("status"));
        assertEquals(Map.of("event", "CALL_ENDED", "data", ended), alice.nextEvent());
        assertEquals(Map.of("event", "CALL_ENDED", "data", ended), bob.nextEvent());
        assertEquals(0, activeCalls(alice.id()));
    }

    private static long callCount() throws SQLException {
        try (var db = DB.getConnection(); var query = db.createStatement();
             var result = query.executeQuery("SELECT count(*) FROM chatflow.calls")) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    private static List<Object> callSnapshot(long callId) throws SQLException {
        try (var db = DB.getConnection(); var query = db.prepareStatement(
                "SELECT * FROM chatflow.calls WHERE id=?")) {
            query.setLong(1, callId);
            try (var result = query.executeQuery()) {
                assertTrue(result.next());
                List<Object> snapshot = new ArrayList<>();
                for (int column = 1; column <= result.getMetaData().getColumnCount(); column++)
                    snapshot.add(result.getObject(column));
                return snapshot;
            }
        }
    }

    @ParameterizedTest(name = "Perte du dernier canal de {0} en état {1} → {2}")
    @CsvSource({"destinataire, RINGING, MISSED", "destinataire, ACCEPTED, ENDED",
            "appelant, ACCEPTED, ENDED"})
    void lastEventConnectionResetEndsTheCall(String disconnectedRole, String initialStatus,
                                             String finalStatus) throws Exception {
        boolean callerDisconnects = "appelant".equals(disconnectedRole);
        try (Peer alice = new Peer(!callerDisconnects); Peer bob = new Peer(callerDisconnects)) {
            long conversation = alice.service.openDirect(alice.token(), bob.id());
            Peer disconnected = callerDisconnects ? alice : bob;
            Peer remaining = callerDisconnects ? bob : alice;
            Map<String, Object> started;
            long callId;
            java.sql.Timestamp answeredAt;
            try (var events = new Socket("127.0.0.1", port)) {
                events.setSoTimeout(5000);
                // Abort the last EVENTS connection with a real TCP reset, not CALL_END or LOGOUT.
                events.setSoLinger(true, 0);
                String token = Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(disconnected.token().getBytes(StandardCharsets.UTF_8));
                events.getOutputStream().write(("EVENTS\t" + token + "\n").getBytes(StandardCharsets.UTF_8));
                var frames = new BufferedReader(new InputStreamReader(events.getInputStream(), StandardCharsets.UTF_8));
                assertTrue(SocketFrames.read(frames).startsWith("OK\t"));
                assertTrue(SocketFrames.read(frames).startsWith("EVENT\t"));

                started = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
                callId = ((Number) started.get("callId")).longValue();
                if (callerDisconnects) assertEquals(Map.of("event", "CALL_INCOMING", "data", started), bob.nextEvent());
                else assertTrue(SocketFrames.read(frames).startsWith("EVENT\t"));
                if ("ACCEPTED".equals(initialStatus)) {
                    var accepted = bob.service.acceptCall(bob.token(), callId);
                    assertEquals("ACCEPTED", accepted.get("status"));
                    if (callerDisconnects) assertTrue(SocketFrames.read(frames).startsWith("EVENT\t"));
                    else assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
                }
                answeredAt = assertCallDatabaseState(callId, initialStatus, "ACCEPTED".equals(initialStatus), false);
            }

            var expected = new java.util.HashMap<>(started);
            expected.put("status", finalStatus);
            assertEquals(Map.of("event", "CALL_ENDED", "data", expected), remaining.nextEvent());
            assertEquals(answeredAt, assertCallDatabaseState(callId, finalStatus, "ACCEPTED".equals(initialStatus), true));
            List<Object> endedSnapshot = callSnapshot(callId);
            assertEquals(0, activeCalls(alice.id()));
            assertThrows(SocketClient.ServerException.class,
                    () -> remaining.service.signalCall(remaining.token(), callId, "ICE_CANDIDATE", "{\"candidate\":\"\"}"));
            assertThrows(SocketClient.ServerException.class,
                    () -> remaining.service.startCall(remaining.token(), disconnected.id(), "AUDIO"));

            disconnected.connectEvents();
            assertTrue(endedSnapshot.equals(callSnapshot(callId)), "Reconnection must not revive the old call.");
            // FIFO message barriers also detect any extra CALL_ENDED or replayed incoming event.
            assertEventChannelsUnchanged(alice, bob, conversation);
            var next = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            long nextId = ((Number) next.get("callId")).longValue();
            assertNotEquals(callId, nextId);
            assertEquals(Map.of("event", "CALL_INCOMING", "data", next), bob.nextEvent());
            var accepted = bob.service.acceptCall(bob.token(), nextId);
            assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());
            assertRelayed(alice, bob, nextId, "OFFER", "v=0\r\n");
            var ended = bob.service.endCall(bob.token(), nextId);
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), alice.nextEvent());
            assertEquals(Map.of("event", "CALL_ENDED", "data", ended), bob.nextEvent());
            assertCallDatabaseState(nextId, "ENDED", true, true);
            assertEquals(0, activeCalls(alice.id()));
            assertTrue(endedSnapshot.equals(callSnapshot(callId)), "A new call must not mutate the old call.");
        }
    }

    private static java.sql.Timestamp assertCallDatabaseState(long callId, String status,
                                                              boolean answered, boolean ended) throws SQLException {
        try (var db = DB.getConnection(); var query = db.prepareStatement(
                "SELECT status, created_at, answered_at, ended_at FROM chatflow.calls WHERE id=?")) {
            query.setLong(1, callId);
            try (var row = query.executeQuery()) {
                assertTrue(row.next());
                assertEquals(status, row.getString("status"));
                var createdAt = row.getTimestamp("created_at");
                var answeredAt = row.getTimestamp("answered_at");
                var endedAt = row.getTimestamp("ended_at");
                assertEquals(answered, answeredAt != null);
                assertEquals(ended, endedAt != null);
                if (answered) assertFalse(answeredAt.before(createdAt));
                if (ended) assertFalse(endedAt.before(answered ? answeredAt : createdAt));
                return answeredAt;
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUDIO", "VIDEO"})
    void offerCanOvertakeTheAcceptResponseWithoutBeingLost(String type) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer();
             var relay = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor();
             var delayed = new SocketService(new SocketClient("127.0.0.1", relay.getLocalPort()))) {
            relay.setSoTimeout(5000);
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), type);
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();
            var pending = new CallSignalBuffer();
            pending.expectIncoming(callId);
            var release = new CountDownLatch(1);
            var proxy = executor.submit(() -> relayOneResponseAfter(relay, release));
            var response = CompletableFuture.supplyAsync(() -> {
                try { return delayed.acceptCall(bob.token(), callId); }
                catch (IOException error) { throw new CompletionException(error); }
            });
            try {
                assertEquals("CALL_ACCEPTED", alice.nextEvent().get("event"));
                String offer = "{\"type\":\"offer\",\"sdp\":\"v=0\\r\\n\"}";
                alice.service.signalCall(alice.token(), callId, "OFFER", offer);
                var event = bob.nextEvent();
                assertEquals("CALL_SIGNAL", event.get("event"));
                var data = assertInstanceOf(Map.class, event.get("data"));
                assertFalse(response.isDone(), "CALL_ACCEPT response is deliberately held; activeCallId is not set yet.");
                assertTrue(pending.offer(((Number) data.get("callId")).longValue(), (String) data.get("payload")));
                release.countDown();
                assertEquals("ACCEPTED", response.get(5, TimeUnit.SECONDS).get("status"));
                pending.activate(callId);
                assertEquals(List.of(offer), pending.drain(callId));
                proxy.get(5, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUDIO", "VIDEO"})
    void acceptanceAndOfferCanOvertakeTheStartResponseWithoutBeingLost(String type) throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer();
             var relay = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor();
             var delayed = new SocketService(new SocketClient("127.0.0.1", relay.getLocalPort()))) {
            relay.setSoTimeout(5000);
            alice.service.openDirect(alice.token(), bob.id());
            var pending = new CallSignalBuffer();
            pending.beginOutgoing();
            var release = new CountDownLatch(1);
            var proxy = executor.submit(() -> relayOneResponseAfter(relay, release));
            var response = CompletableFuture.supplyAsync(() -> {
                try { return delayed.startCall(alice.token(), bob.id(), type); }
                catch (IOException error) { throw new CompletionException(error); }
            });
            try {
                var incoming = bob.nextEvent();
                assertEquals("CALL_INCOMING", incoming.get("event"));
                long callId = ((Number) ((Map<?, ?>) incoming.get("data")).get("callId")).longValue();
                bob.service.acceptCall(bob.token(), callId);
                var accepted = alice.nextEvent();
                assertEquals("CALL_ACCEPTED", accepted.get("event"));
                pending.acceptedBeforeStart(callId);
                String offer = "{\"type\":\"offer\",\"sdp\":\"v=0\\r\\n\"}";
                bob.service.signalCall(bob.token(), callId, "OFFER", offer);
                var event = alice.nextEvent();
                assertEquals("CALL_SIGNAL", event.get("event"));
                var data = assertInstanceOf(Map.class, event.get("data"));
                assertFalse(response.isDone(), "CALL_START response is held while events already arrive.");
                assertTrue(pending.offer(((Number) data.get("callId")).longValue(), (String) data.get("payload")));
                release.countDown();
                long returnedId = ((Number) response.get(5, TimeUnit.SECONDS).get("callId")).longValue();
                assertEquals(callId, returnedId);
                assertTrue(pending.activate(returnedId), "Caller must start media even if CALL_ACCEPTED arrived early.");
                assertEquals(List.of(offer), pending.drain(callId));
                proxy.get(5, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
    }

    /** Delay only the response channel; the real server's event channels remain live. */
    private static Void relayOneResponseAfter(ServerSocket relay, CountDownLatch release) throws Exception {
        try (var client = relay.accept(); var upstream = new Socket("127.0.0.1", port)) {
            client.setSoTimeout(5000);
            upstream.setSoTimeout(5000);
            var request = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            var response = new BufferedReader(new InputStreamReader(upstream.getInputStream(), StandardCharsets.UTF_8));
            upstream.getOutputStream().write((SocketFrames.read(request) + "\n").getBytes(StandardCharsets.UTF_8));
            String frame = SocketFrames.read(response);
            assertNotNull(frame);
            assertTrue(release.await(5, TimeUnit.SECONDS));
            client.getOutputStream().write((frame + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return null;
    }

    @Test void lostCallEndResponseIsATransportErrorAndPeerStillSeesTheEnd() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer();
             var relay = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor();
             var interrupted = new SocketService(new SocketClient("127.0.0.1", relay.getLocalPort()))) {
            relay.setSoTimeout(5000);
            alice.service.openDirect(alice.token(), bob.id());
            var ringing = alice.service.startCall(alice.token(), bob.id(), "AUDIO");
            assertEquals(Map.of("event", "CALL_INCOMING", "data", ringing), bob.nextEvent());
            long callId = ((Number) ringing.get("callId")).longValue();
            var accepted = bob.service.acceptCall(bob.token(), callId);
            assertEquals(Map.of("event", "CALL_ACCEPTED", "data", accepted), alice.nextEvent());

            var reply = executor.submit(() -> {
                try (var client = relay.accept(); var server = new Socket("127.0.0.1", port)) {
                    client.setSoTimeout(5000);
                    server.setSoTimeout(5000);
                    var request = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                    var response = new BufferedReader(new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));
                    server.getOutputStream().write((SocketFrames.read(request) + "\n").getBytes(StandardCharsets.UTF_8));
                    // Read the real server response, then close without delivering it.
                    return SocketFrames.read(response);
                }
            });
            var error = assertThrows(IOException.class, () -> interrupted.endCall(bob.token(), callId));
            assertFalse(error instanceof SocketClient.ServerException);
            assertTrue(reply.get(5, TimeUnit.SECONDS).startsWith("OK\t"));

            var expected = new java.util.HashMap<>(ringing);
            expected.put("status", "ENDED");
            assertEquals(Map.of("event", "CALL_ENDED", "data", expected), alice.nextEvent());
            assertEquals(Map.of("event", "CALL_ENDED", "data", expected), bob.nextEvent());
            assertEquals(0, activeCalls(alice.id()));
        }
    }

    @Test void offlineReceiverCannotBeCalled() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer()) {
            alice.service.openDirect(alice.token(), bob.id());
            bob.service.logout(bob.token());
            assertThrows(SocketClient.ServerException.class,
                    () -> alice.service.startCall(alice.token(), bob.id(), "AUDIO"));
            assertEquals(0, activeCalls(alice.id()));
        }
    }

    @Test void receiverDisconnectingDuringCreationDoesNotLeaveAnActiveCall() throws Exception {
        try (Peer alice = new Peer(); Peer bob = new Peer(); var executor = Executors.newSingleThreadExecutor();
             var gate = DB.getConnection()) {
            alice.service.openDirect(alice.token(), bob.id());
            gate.setAutoCommit(false);
            try (var lock = gate.prepareStatement(
                    "SELECT pg_advisory_xact_lock(hashtextextended('chatflow-user:' || ?::text, 0))")) {
                lock.setLong(1, Math.min(alice.id(), bob.id()));
                lock.execute();
            }
            var start = executor.submit(() -> alice.service.startCall(alice.token(), bob.id(), "AUDIO"));
            try {
                awaitBlockedCall();
                bob.service.logout(bob.token());
            } finally {
                gate.rollback();
            }
            var failure = assertThrows(ExecutionException.class, () -> start.get(5, TimeUnit.SECONDS));
            var refused = assertInstanceOf(SocketClient.ServerException.class, failure.getCause());
            assertTrue(refused.getMessage().contains("n'est plus joignable"), refused.getMessage());
            assertEquals(0, activeCalls(alice.id()));

            try (Peer nextReceiver = new Peer()) {
                alice.service.openDirect(alice.token(), nextReceiver.id());
                var retried = alice.service.startCall(alice.token(), nextReceiver.id(), "AUDIO");
                assertEquals(Map.of("event", "CALL_INCOMING", "data", retried), nextReceiver.nextEvent());
            }
        }
    }

    private static void awaitBlockedCall() throws Exception {
        try (var db = DB.getConnection(); var statement = db.createStatement()) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                while (true) {
                    try (var locks = statement.executeQuery(
                            "SELECT 1 FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")) {
                        if (locks.next()) return;
                    }
                    Thread.sleep(25);
                }
            });
        }
    }

    private static int activeCalls(long callerId) throws SQLException {
        try (var db = DB.getConnection(); var query = db.prepareStatement(
                "SELECT count(*) FROM chatflow.calls WHERE caller_id=? AND status IN ('RINGING','ACCEPTED')")) {
            query.setLong(1, callerId);
            try (var result = query.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private static final class Peer implements AutoCloseable {
        final SocketService service = new SocketService(new SocketClient("127.0.0.1", port));
        final BlockingQueue<Object> events = new LinkedBlockingQueue<>();
        final SocketClient.AuthResult account;

        Peer() throws Exception {
            this(true);
        }

        Peer(boolean subscribe) throws Exception {
            int n = ACCOUNT_NUMBER.incrementAndGet();
            account = service.register("+21274100%04d".formatted(n), "call_s4_" + n,
                    "Call Test " + n, "ChatFlow123!");
            try {
                assertTrue(account.successful(), account.message());
                if (subscribe) connectEvents();
            } catch (Exception | AssertionError error) {
                close();
                throw error;
            }
        }

        long id() { return account.userId(); }
        String token() { return account.token(); }

        SocketClient.EventConnection connectEvents() throws InterruptedException {
            var connection = service.listenEvents(token(), events::add, events::add);
            assertEquals("CONNECTED", nextEvent().get("event"));
            return connection;
        }

        Map<?, ?> nextEvent() throws InterruptedException {
            Object event = events.poll(5, TimeUnit.SECONDS);
            return assertInstanceOf(Map.class, event, () -> "Expected event, got " + event);
        }

        @Override public void close() { service.close(); }
    }
}
