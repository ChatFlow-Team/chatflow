package com.chaflow.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chaflow.shared.SocketFrames;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import java.util.concurrent.ConcurrentHashMap;

public final class SocketClient implements AutoCloseable {
    private final String host;
    private final int port;
    private final Set<Socket> requests = ConcurrentHashMap.newKeySet();
    private final Set<EventConnection> listeners = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public SocketClient() {
        this(ClientConfig.host(), ClientConfig.port());
    }

    public SocketClient(String host, int port) {
        this.host = Objects.requireNonNull(host);
        this.port = port;
    }
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();
    private static final ObjectMapper JSON = new ObjectMapper();

    public AuthResult login(String phone, String password) {
        return auth("LOGIN", phone, password);
    }

    public AuthResult register(String phone, String username, String displayName, String password) {
        return auth("REGISTER", phone, username, displayName, password);
    }

    private AuthResult auth(String command, String... values) {
        try {
            Map<String, Object> account = JSON.readValue(raw(command, values), new TypeReference<>() {});
            String displayName = stringValue(account, "displayName");
            return new AuthResult(true, numberValue(account, "id"), stringValue(account, "phone"),
                    stringValue(account, "username"), displayName, stringValue(account, "token"),
                    "Welcome, " + displayName + "!");
        } catch (Exception exception) {
            return AuthResult.failure(message(exception));
        }
    }

    public List<Map<String, Object>> search(String token, String query) throws IOException {
        return list("SEARCH_USERS", token, query);
    }

    public Map<String, Object> friendRequest(String token, long target) throws IOException {
        return object("FRIEND_REQUEST", token, Long.toString(target));
    }

    public Map<String, Object> respond(String token, long requestId, boolean accept) throws IOException {
        return object("FRIEND_RESPOND", token, Long.toString(requestId), Boolean.toString(accept));
    }

    public List<Map<String, Object>> friendRequests(String token) throws IOException {
        return list("FRIEND_REQUESTS", token);
    }

    public List<Map<String, Object>> friends(String token) throws IOException {
        return list("FRIENDS", token);
    }

    public Map<String, Object> removeFriend(String token, long userId) throws IOException {
        return object("FRIEND_REMOVE", token, Long.toString(userId));
    }

    public long openDirect(String token, long target) throws IOException {
        return numberValue(object("OPEN_DIRECT", token, Long.toString(target)), "conversationId");
    }

    public List<Map<String, Object>> conversations(String token) throws IOException {
        return list("CONVERSATIONS", token);
    }

    public Map<String,Object> createGroup(String token, String name, List<Long> memberIds) throws IOException {
        String ids = memberIds == null ? "" : String.join(",", memberIds.stream().map(String::valueOf).toList());
        return object("GROUP_CREATE", token, name, ids);
    }

    public Map<String,Object> addGroupMember(String token, long conversationId, long userId) throws IOException {
        return object("GROUP_ADD_MEMBER", token, Long.toString(conversationId), Long.toString(userId));
    }

    public List<Map<String,Object>> groupMembers(String token, long conversationId) throws IOException {
        return list("GROUP_MEMBERS", token, Long.toString(conversationId));
    }
    public Map<String,Object> removeGroupMember(String token,long conversationId,long userId)throws IOException {
        return object("GROUP_REMOVE_MEMBER",token,Long.toString(conversationId),Long.toString(userId));
    }
    public Map<String,Object> renameGroup(String token,long conversationId,String name)throws IOException {
        return object("GROUP_RENAME",token,Long.toString(conversationId),name);
    }

    public List<Map<String, Object>> messages(String token, long conversation) throws IOException {
        return list("MESSAGES", token, Long.toString(conversation));
    }

    public Map<String, Object> sendMessage(String token, long conversation, String content) throws IOException {
        return object("SEND_MESSAGE", token, Long.toString(conversation), content);
    }

    public Map<String, Object> startCall(String token, long receiverId, String type) throws IOException {
        return object("CALL_START", token, Long.toString(receiverId), type);
    }

    public Map<String, Object> acceptCall(String token, long callId) throws IOException {
        return object("CALL_ACCEPT", token, Long.toString(callId));
    }

    public Map<String, Object> rejectCall(String token, long callId) throws IOException {
        return object("CALL_REJECT", token, Long.toString(callId));
    }

    public Map<String, Object> endCall(String token, long callId) throws IOException {
        return object("CALL_END", token, Long.toString(callId));
    }

    public Map<String, Object> signalCall(String token, long callId, String signalType, String payload)
            throws IOException {
        return object("CALL_SIGNAL", token, Long.toString(callId), signalType, payload);
    }

    public Map<String, Object> startGroupCall(String token, long conversationId, String type) throws IOException {
        return object("GROUP_CALL_START", token, Long.toString(conversationId), type);
    }

    public Map<String, Object> joinGroupCall(String token, long callId) throws IOException {
        return object("GROUP_CALL_JOIN", token, Long.toString(callId));
    }

    public Map<String, Object> declineGroupCall(String token, long callId) throws IOException {
        return object("GROUP_CALL_DECLINE", token, Long.toString(callId));
    }

    public Map<String, Object> leaveGroupCall(String token, long callId) throws IOException {
        return object("GROUP_CALL_LEAVE", token, Long.toString(callId));
    }

    public Map<String, Object> endGroupCall(String token, long callId) throws IOException {
        return object("GROUP_CALL_END", token, Long.toString(callId));
    }

    public Map<String, Object> iceConfig(String token, long callId, boolean groupCall) throws IOException {
        return object("ICE_CONFIG", token, groupCall ? "GROUP" : "PRIVATE", Long.toString(callId));
    }

    public Map<String, Object> signalGroupCall(String token, long callId, long targetUserId,
                                                String signalType, String payload) throws IOException {
        return object("GROUP_CALL_SIGNAL", token, Long.toString(callId), signalType,
                Long.toString(targetUserId), payload);
    }

    public Map<String, Object> uploadAttachment(String token, long conversation, String filename,
                                               String contentType, String base64Data) throws IOException {
        return object("UPLOAD_ATTACHMENT", token, Long.toString(conversation), filename, contentType, base64Data);
    }

    public Map<String, Object> downloadAttachment(String token, long blobId) throws IOException {
        return object("DOWNLOAD_ATTACHMENT", token, Long.toString(blobId));
    }

    /** The server explicitly rejected the request, unlike an unconfirmed network transfer. */
    public static final class ServerException extends IOException {
        public ServerException(String message) { super(message); }
    }

    public void logout(String token) throws IOException {
        raw("LOGOUT", token);
    }

    /** Called on a background thread to interrupt in-flight requests and event reads. */
    @Override
    public void close() {
        closed = true;
        listeners.forEach(EventConnection::close);
        requests.forEach(SocketClient::closeSocket);
    }

    private static void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // The socket is already closed or unusable.
        }
    }

    public EventConnection listenEvents(String token, Consumer<Map<String, Object>> onEvent,
                                        Consumer<Exception> onError) {
        EventConnection connection = new EventConnection(host, port, token, onEvent, onError, listeners::remove);
        listeners.add(connection);
        if (closed || Thread.currentThread().isInterrupted()) connection.close();
        else connection.start();
        return connection;
    }

    public static final class EventConnection implements AutoCloseable {
        private final String host;
        private final int port;
        private final String token;
        private final Consumer<EventConnection> onClose;
        private final Consumer<Map<String, Object>> onEvent;
        private final Consumer<Exception> onError;
        private volatile Socket socket;
        private volatile boolean closed;
        private Thread thread;

        private EventConnection(String host, int port, String token, Consumer<Map<String, Object>> onEvent,
                                Consumer<Exception> onError, Consumer<EventConnection> onClose) {
            this.onClose = onClose;
            this.host = host;
            this.port = port;
            this.token = Objects.requireNonNull(token);
            this.onEvent = Objects.requireNonNull(onEvent);
            this.onError = Objects.requireNonNull(onError);
        }

        private void start() {
            thread = new Thread(this::listen, "chaflow-realtime-events");
            thread.setDaemon(true);
            thread.start();
        }

        private void listen() {
            long delayMillis = 1000;
            try {
                while (!closed && !Thread.currentThread().isInterrupted()) {
                    try (Socket connection = new Socket()) {
                        socket = connection;
                        if (closed) break;
                        connection.connect(new InetSocketAddress(host, port), 4000);
                        connection.setSoTimeout(4000);
                        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                                connection.getOutputStream(), StandardCharsets.UTF_8));
                             BufferedReader reader = new BufferedReader(new InputStreamReader(
                                     connection.getInputStream(), StandardCharsets.UTF_8))) {
                            writer.write("EVENTS\t" + ENC.encodeToString(token.getBytes(StandardCharsets.UTF_8)));
                            writer.newLine();
                            writer.flush();

                            String handshake = SocketFrames.read(reader);
                            if (handshake == null) throw new IOException("Server closed the realtime connection.");
                            String[] hello = handshake.split("\\t", -1);
                            if (hello.length != 2) throw new IOException("Invalid realtime handshake.");
                            String payload = new String(DEC.decode(hello[1]), StandardCharsets.UTF_8);
                            if ("ERROR".equals(hello[0])) throw new ServerException(payload);
                            if (!"OK".equals(hello[0])) throw new IOException("Unexpected realtime handshake.");

                            delayMillis = 1000;
                            connection.setSoTimeout(0);
                            String line;
                            while (!closed && (line = SocketFrames.read(reader)) != null) {
                                String[] parts = line.split("\\t", -1);
                                if (parts.length != 2 || !"EVENT".equals(parts[0])) {
                                    throw new IOException("Invalid realtime event frame.");
                                }
                                String json = new String(DEC.decode(parts[1]), StandardCharsets.UTF_8);
                                Map<String, Object> event = JSON.readValue(json, new TypeReference<>() {});
                                if ("PING".equals(event.get("event"))) {
                                    // A server that pings must keep doing so; silence means a dead link.
                                    connection.setSoTimeout(60000);
                                    writer.write("PONG");
                                    writer.newLine();
                                    writer.flush();
                                    continue;
                                }
                                onEvent.accept(event);
                            }
                            if (!closed) throw new IOException("Realtime connection was closed by the server.");
                        }
                    } catch (Exception exception) {
                        if (closed || Thread.currentThread().isInterrupted()) break;
                        onError.accept(exception);
                        // Authentication/protocol rejections are not transient network failures.
                        if (exception instanceof ServerException) break;
                        try {
                            Thread.sleep(delayMillis);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        delayMillis = Math.min(delayMillis * 2, 15000);
                    } finally {
                        socket = null;
                    }
                }
            } finally {
                onClose.accept(this);
            }
        }

        @Override
        public void close() {
            closed = true;
            Socket current = socket;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException ignored) {
                }
            }
            if (thread != null) thread.interrupt();
            onClose.accept(this);
        }
    }

    private List<Map<String, Object>> list(String command, String token, String... values) throws IOException {
        return JSON.convertValue(JSON.readTree(raw(command, prepend(token, values))), new TypeReference<>() {});
    }

    private Map<String, Object> object(String command, String token, String... values) throws IOException {
        return JSON.readValue(raw(command, prepend(token, values)), new TypeReference<>() {});
    }

    private static String[] prepend(String token, String[] values) {
        String[] all = new String[values.length + 1];
        all[0] = token;
        System.arraycopy(values, 0, all, 1, values.length);
        return all;
    }

    private String raw(String command, String... values) throws IOException {
        StringBuilder request = new StringBuilder(command);
        for (String value : values) {
            request.append('\t').append(ENC.encodeToString((value == null ? "" : value)
                    .getBytes(StandardCharsets.UTF_8)));
        }
        boolean callRequest = command.startsWith("CALL_");
        long started = System.nanoTime();
        String phase = "connect";
        Socket socket = new Socket();
        requests.add(socket);
        try (socket) {
            if (closed || Thread.currentThread().isInterrupted()) {
                throw new SocketException("Client connection closed.");
            }
            socket.connect(new InetSocketAddress(host, port), 4000);
            socket.setSoTimeout(switch (command) {
                case "UPLOAD_ATTACHMENT", "DOWNLOAD_ATTACHMENT" -> 120000;
                case "LOGOUT" -> 4000;
                default -> 12000;
            });
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(new InputStreamReader(
                         socket.getInputStream(), StandardCharsets.UTF_8))) {
                writer.write(request.toString());
                writer.newLine();
                writer.flush();
                phase = "response";
                String response = SocketFrames.read(reader);
                if (response == null) throw new IOException("Server closed the connection.");
                String[] parts = response.split("\\t", -1);
                if (parts.length != 2) throw new IOException("Unexpected server response.");
                String payload = new String(DEC.decode(parts[1]), StandardCharsets.UTF_8);
                if ("ERROR".equals(parts[0])) throw new ServerException(payload);
                if (!"OK".equals(parts[0])) throw new IOException("Unexpected server response.");
                return payload;
            }
        } catch (SocketTimeoutException error) {
            if (callRequest) System.getLogger("com.chaflow.calls.transport").log(System.Logger.Level.WARNING,
                    "{0} timeout phase={1}; elapsedMs={2}", command, phase, (System.nanoTime() - started) / 1_000_000);
            throw error;
        } catch (IllegalArgumentException error) {
            throw new IOException("Unexpected server response.", error);
        } finally {
            requests.remove(socket);
        }
    }

    public static String message(Exception exception) {
        if (exception instanceof SocketTimeoutException) {
            return "Connection timed out. Please try again.";
        }

        if (exception instanceof ConnectException) {
            return "Cannot connect to ChaFlow server. Please check your connection.";
        }

        if (exception instanceof SocketException) {
            return "Connection interrupted. Please try again.";
        }

        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? "An unexpected communication error occurred."
                : message;
    }

    private static String stringValue(Map<String, Object> values, String key) {
        return Objects.toString(values.get(key), "");
    }

    private static long numberValue(Map<String, Object> values, String key) {
        return ((Number) values.get(key)).longValue();
    }

    public record AuthResult(boolean successful, long userId, String phone, String username,
                             String displayName, String token, String message) {
        static AuthResult failure(String message) {
            return new AuthResult(false, -1, "", "", "", "", message);
        }
    }
}
