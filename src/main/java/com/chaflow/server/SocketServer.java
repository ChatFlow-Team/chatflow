
package com.chaflow.server;

import com.chaflow.server.service.AuthService;
import com.chaflow.server.service.ChatService;
import com.chaflow.server.controller.AuthController;
import com.chaflow.server.controller.ChatController;
import com.chaflow.server.dao.ChatDAO;
import com.chaflow.server.dao.UtilisateurDaoJdbc;
import com.chaflow.server.db.Database;
import com.chaflow.server.repository.JdbcChatRepository;
import com.chaflow.server.repository.JdbcUserRepository;
import com.chaflow.server.config.ServerConfig;
import com.chaflow.server.socket.ClientConnectionRegistry;
import com.chaflow.server.storage.StorageService;
import com.chaflow.server.storage.AttachmentException;
import com.chaflow.shared.SocketFrames;
import java.nio.file.AccessDeniedException;
import java.sql.SQLException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chaflow.server.dao.CallDAO;
import com.chaflow.server.service.CallService;
import com.chaflow.server.dao.GroupCallDAO;
import com.chaflow.server.model.Call;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class SocketServer {
    private static final int PORT = ServerConfig.port();
    private static final AuthController AUTH = new AuthController(
            new AuthService(new JdbcUserRepository(new UtilisateurDaoJdbc(Database.getDataSource()))));
    private static final ChatController CHAT = new ChatController(
            new ChatService(new JdbcChatRepository(new ChatDAO(Database.getDataSource()))));
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();
    private static final ConcurrentMap<String, Long> SESSIONS = new ConcurrentHashMap<>();
    private static final ClientConnectionRegistry CONNECTIONS = new ClientConnectionRegistry();
    private static final StorageService STORAGE = new StorageService(Database.getDataSource());

    // Gestion des appels audio et vidéo.
    private static final CallService CALLS =
            new CallService(new CallDAO(Database.getDataSource()));
    private static final GroupCallDAO GROUP_CALLS = new GroupCallDAO(Database.getDataSource());

    public static void main(String[] args) throws Exception {
        Database.migrate();
        System.out.println("Flyway migrations completed. ChaFlow database is ready.");
        // Sessions live in memory, so no call can survive a restart.
        CALLS.endAllActive();
        GROUP_CALLS.endAllActive();
        ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "chaflow-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        heartbeat.scheduleWithFixedDelay(() -> CONNECTIONS.publishAll(Map.of("event", "PING", "data", Map.of())),
                20, 20, TimeUnit.SECONDS);
        ExecutorService clients = Executors.newCachedThreadPool();
        // Bind explicitly to all IPv4 interfaces so LAN clients can connect,
        // not only processes running on the server computer itself.
        try (ServerSocket server = new ServerSocket(PORT, 50,
                java.net.InetAddress.getByName("0.0.0.0"))) {
            System.out.println("ChaFlow socket server listening on 0.0.0.0:" + PORT);
            while (true) { Socket socket = server.accept(); clients.submit(() -> handle(socket)); }
        } finally { clients.shutdown(); }
    }

    private static void handle(Socket socket) {
        try (socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            socket.setSoTimeout(120000);
            String request = SocketFrames.read(reader);
            if (request != null && request.startsWith("EVENTS\t")) {
                handleEventConnection(socket, reader, writer, request);
                return;
            }
            String response = process(request);
            writer.write(response); writer.newLine(); writer.flush();
        } catch (Exception e) { System.err.println("Client request failed: " + e.getMessage()); }
    }

    private static void handleEventConnection(Socket socket, BufferedReader reader, BufferedWriter writer, String request) {
        ClientConnectionRegistry.Subscriber subscriber = null;
        Long disconnectedUserId = null;

        try {
            String[] fields = request.split("\\t", -1);
            if (fields.length != 2) throw new IllegalArgumentException("Invalid event subscription request.");
            String token = dec(fields[1]);
            Long userId = SESSIONS.get(token);
            if (userId == null) throw new IllegalArgumentException("Session expired. Please sign in again.");

            // On conserve l'identifiant pour traiter les appels à la déconnexion.
            disconnectedUserId = userId;

            socket.setSoTimeout(0);
            writer.write("OK\t" + enc(JSON.writeValueAsString(Map.of("eventChannel", "CONNECTED"))));
            writer.newLine();
            writer.flush();

            synchronized (writer) {
                subscriber = CONNECTIONS.register(userId, token, socket, writer);
                if (!SESSIONS.containsKey(token))
                    throw new IllegalArgumentException("Session expired. Please sign in again.");

                writer.write("EVENT\t" + enc(JSON.writeValueAsString(Map.of("event", "CONNECTED", "data", Map.of()))));
                writer.newLine();
                writer.flush();
            }

            String line;
            while ((line = reader.readLine()) != null) {
                // Once a client answers pings, a minute of silence means its link is dead.
                // Older clients never answer and keep the previous no-timeout behaviour.
                if ("PONG".equals(line)) socket.setSoTimeout(60000);
            }

        } catch (IllegalArgumentException e) {
            try { writer.write("ERROR\t" + enc(e.getMessage())); writer.newLine(); writer.flush(); } catch (IOException ignored) { }
        } catch (IOException e) {
            System.out.println("Realtime connection closed: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("Could not establish realtime connection: " + e.getMessage());
        } finally {
            CONNECTIONS.unregister(subscriber);

            // Remove the disconnected user from active group calls as well as private calls.
            if (disconnectedUserId != null && !CONNECTIONS.isConnected(disconnectedUserId)) {
                try {
                    for (Map<String,Object> change : GROUP_CALLS.leaveAllForUser(disconnectedUserId)) {
                        long callId = ((Number)change.get("callId")).longValue();
                        Map<String,Object> event = Map.of("event","GROUP_CALL_PARTICIPANT_LEFT","data",change);
                        if (((Number)change.get("remainingParticipants")).intValue() == 0) {
                            publishGroupCallEnded(GROUP_CALLS.invitedUsers(callId), callId);
                        } else {
                            try { for (Long recipient : GROUP_CALLS.joinedUsers(disconnectedUserId,callId)) CONNECTIONS.publish(recipient,event); }
                            catch (IllegalArgumentException ignored) { /* call ended in the meantime */ }
                        }
                    }
                } catch (Exception e) {
                    System.err.println("Could not remove disconnected group-call participant: " + e.getMessage());
                }
            }

            // Terminer the private calls if the user no longer has a connection.
            if (disconnectedUserId != null
                    && !CONNECTIONS.isConnected(disconnectedUserId)) {
                try {
                    for (Call call : CALLS.endActiveForUser(disconnectedUserId)) {
                        Map<String, Object> data = CallService.asMap(call);
                        Map<String, Object> ended = Map.of(
                                "event", "CALL_ENDED",
                                "data", data
                        );

                        CONNECTIONS.publish(call.callerId(), ended);
                        CONNECTIONS.publish(call.receiverId(), ended);
                    }
                } catch (Exception e) {
                    System.err.println("Could not close calls after disconnect: " + e.getMessage());
                }
            }
        }
    }

    private static String process(String request) {
        try {
            if (request == null || request.isBlank()) throw new IllegalArgumentException("Empty request.");
            String[] f = request.split("\\t", -1);
            String cmd=f[0]; Object result;

            if ("LOGIN".equals(cmd) && f.length==3) {
                AuthService.Account a=AUTH.login(dec(f[1]),dec(f[2])); result=account(a);
            } else if ("REGISTER".equals(cmd) && f.length==5) {
                AuthService.Account a=AUTH.register(dec(f[1]),dec(f[2]),dec(f[3]),dec(f[4])); result=account(a);
            } else {
                if(f.length<2)throw new IllegalArgumentException("Authentication required.");
                Long me=SESSIONS.get(dec(f[1])); if(me==null)throw new IllegalArgumentException("Session expired. Please sign in again.");

                result=switch(cmd){

                    case "SEARCH_USERS" -> { require(f,3); yield CHAT.searchUsers(me,dec(f[2])); }

                    case "FRIEND_REQUEST" -> { require(f,3); yield CHAT.sendFriendRequest(me,Long.parseLong(dec(f[2]))); }

                    case "FRIEND_RESPOND" -> { require(f,4); CHAT.respondFriendRequest(me,Long.parseLong(dec(f[2])),Boolean.parseBoolean(dec(f[3]))); yield Map.of("message","Friend request updated."); }

                    case "FRIEND_REQUESTS" -> CHAT.friendRequests(me);

                    case "FRIENDS" -> CHAT.friends(me);

                    case "FRIEND_REMOVE" -> { require(f,3); CHAT.removeFriend(me,Long.parseLong(dec(f[2]))); yield Map.of("message","Friend removed."); }

                    case "OPEN_DIRECT" -> { require(f,3); yield Map.of("conversationId",CHAT.openDirectConversation(me,Long.parseLong(dec(f[2])))); }

                    case "GROUP_CREATE" -> {
                        require(f,4);
                        List<Long> members = dec(f[3]).isBlank() ? List.of() : Arrays.stream(dec(f[3]).split(","))
                                .map(String::trim).filter(v -> !v.isEmpty()).map(Long::parseLong).toList();
                        Map<String,Object> group = CHAT.createGroup(me, dec(f[2]), members);
                        long conversationId = ((Number) group.get("conversationId")).longValue();
                        Map<String,Object> event = Map.of("event","GROUP_CONVERSATION_UPDATED","data",Map.of("conversationId",conversationId));
                        for (Long recipient : CHAT.activeParticipantIds(me, conversationId)) CONNECTIONS.publish(recipient,event);
                        yield group;
                    }
                    case "GROUP_ADD_MEMBER" -> {
                        require(f,4);
                        long conversationId = Long.parseLong(dec(f[2]));
                        long target = Long.parseLong(dec(f[3]));
                        Map<String,Object> member = CHAT.addGroupMember(me, conversationId, target);
                        Map<String,Object> event = Map.of("event","GROUP_CONVERSATION_UPDATED","data",Map.of("conversationId",conversationId));
                        for (Long recipient : CHAT.activeParticipantIds(me, conversationId)) CONNECTIONS.publish(recipient,event);
                        CONNECTIONS.publish(target,event);
                        Map<String,Object> liveInvitation = GROUP_CALLS.inviteNewMember(me, conversationId, target);
                        if (liveInvitation != null) {
                            boolean delivered = CONNECTIONS.publish(target,Map.of("event","GROUP_CALL_INVITED","data",liveInvitation));
                            if (!delivered) throw new IllegalArgumentException("Membre ajouté au groupe, mais il est hors ligne : il ne peut pas recevoir l'invitation à l'appel maintenant.");
                        }
                        yield member;
                    }
                    case "GROUP_MEMBERS" -> { require(f,3); yield CHAT.groupMembers(me,Long.parseLong(dec(f[2]))); }
                    case "GROUP_RENAME" -> {
                        require(f,4); long conversationId=Long.parseLong(dec(f[2]));
                        Map<String,Object> renamed=CHAT.renameGroup(me,conversationId,dec(f[3]));
                        Map<String,Object> event=Map.of("event","GROUP_CONVERSATION_UPDATED","data",Map.of("conversationId",conversationId));
                        for(Long recipient:CHAT.activeParticipantIds(me,conversationId)) CONNECTIONS.publish(recipient,event);
                        yield renamed;
                    }
                    case "GROUP_REMOVE_MEMBER" -> {
                        require(f,4);
                        long conversationId=Long.parseLong(dec(f[2]));
                        long target=Long.parseLong(dec(f[3]));
                        Map<String,Object> removalResult=CHAT.removeGroupMember(me,conversationId,target);
                        Map<String,Object> event=Map.of("event","GROUP_CONVERSATION_UPDATED","data",Map.of("conversationId",conversationId));
                        // Notify the remaining participants only after the database confirms the removal.
                        for(Long recipient:CHAT.activeParticipantIds(me,conversationId)) CONNECTIONS.publish(recipient,event);
                        if(target!=me) CONNECTIONS.publish(target,event);
                        yield removalResult;
                    }

                    case "CONVERSATIONS" -> {
                        var conversations = CHAT.conversations(me);
                        for (var conversation : conversations) {
                            if (conversation.get("otherId") instanceof Number other) {
                                conversation.put("status", CONNECTIONS.isConnected(other.longValue())
                                        ? "EN_LIGNE" : "HORS_LIGNE");
                            }
                        }
                        yield conversations;
                    }

                    case "MESSAGES" -> { require(f,3); yield CHAT.messages(me,Long.parseLong(dec(f[2])),200); }

                    case "SEND_MESSAGE" -> {
                        require(f,4);
                        long conversationId = Long.parseLong(dec(f[2]));
                        Map<String,Object> message = CHAT.sendMessage(me, conversationId, dec(f[3]));
                        Map<String,Object> event = Map.of(
                                "event", "MESSAGE_RECEIVED",
                                "data", Map.of("conversationId", conversationId, "message", message));
                        for (Long recipientId : CHAT.activeParticipantIds(me, conversationId)) {
                            CONNECTIONS.publish(recipientId, event);
                        }
                        yield message;
                    }

                    // SCRUM-116 - Diyae Fanoui : traitement de l'envoi d'une pièce jointe via Socket.
                    case "UPLOAD_ATTACHMENT" -> {
                        require(f,6);
                        long conversationId = Long.parseLong(dec(f[2]));
                        byte[] bytes = Base64.getDecoder().decode(dec(f[5]));
                        Map<String,Object> uploaded = attachmentRequest(
                                () -> STORAGE.upload(me, conversationId, dec(f[3]), dec(f[4]), bytes));
                        Map<String,Object> event = Map.of("event","MESSAGE_RECEIVED",
                                "data",Map.of("conversationId",conversationId,"message",uploaded));
                        for (Long recipientId : CHAT.activeParticipantIds(me, conversationId)) CONNECTIONS.publish(recipientId,event);
                        yield uploaded;
                    }

                    // SCRUM-116 - Diyae Fanoui : traitement du téléchargement d'une pièce jointe via Socket.
                    case "DOWNLOAD_ATTACHMENT" -> {
                        require(f,3);
                        yield attachmentRequest(() -> STORAGE.download(me, Long.parseLong(dec(f[2]))));
                    }

                    // Gestion des appels audio et vidéo.

                    case "CALL_START" -> {
                        require(f,4);

                        long receiver = Long.parseLong(dec(f[2]));
                        String callType = dec(f[3]);

                        if (!CONNECTIONS.isConnected(receiver)) {
                            throw new IllegalArgumentException("Cet utilisateur n'est pas connecté.");
                        }

                        Call call = CALLS.start(me, receiver, callType);
                        Map<String,Object> data = CallService.asMap(call);

                        boolean notified = CONNECTIONS.publish(receiver, Map.of(
                                "event", "CALL_INCOMING",
                                "data", data
                        ));
                        if (!notified) {
                            CALLS.markMissedIfRinging(call.id());
                            throw new IllegalArgumentException("Le destinataire n'est plus joignable.");
                        }

                        yield data;
                    }

                    case "CALL_ACCEPT" -> {
                        require(f,3);

                        long callId = Long.parseLong(dec(f[2]));
                        long callerId = CALLS.otherParticipant(me, callId);

                        if (!CONNECTIONS.isConnected(callerId)) {
                            throw new IllegalArgumentException("L'appelant n'est plus connecté.");
                        }

                        Call call = CALLS.accept(me, callId);
                        Map<String,Object> data = CallService.asMap(call);

                        CONNECTIONS.publish(call.callerId(), Map.of(
                                "event", "CALL_ACCEPTED",
                                "data", data
                        ));

                        yield data;
                    }

                    case "CALL_REJECT" -> {
                        require(f,3);

                        Call call = CALLS.reject(me, Long.parseLong(dec(f[2])));
                        Map<String,Object> data = CallService.asMap(call);

                        CONNECTIONS.publish(call.callerId(), Map.of(
                                "event", "CALL_REJECTED",
                                "data", data
                        ));

                        yield data;
                    }

                    case "CALL_END" -> {
                        require(f,3);

                        Call call = CALLS.end(me, Long.parseLong(dec(f[2])));
                        Map<String,Object> data = CallService.asMap(call);

                        Map<String,Object> event = Map.of(
                                "event", "CALL_ENDED",
                                "data", data
                        );

                        CONNECTIONS.publish(call.callerId(), event);
                        CONNECTIONS.publish(call.receiverId(), event);

                        yield data;
                    }

                    case "CALL_SIGNAL" -> {
                        require(f,5);

                        long callId = Long.parseLong(dec(f[2]));
                        String signalType = dec(f[3]);
                        String payload = dec(f[4]);

                        long target = CALLS.signalTarget(me, callId, signalType, payload);

                        Map<String,Object> data = Map.of(
                                "callId", callId,
                                "fromUserId", me,
                                "signalType", signalType.toUpperCase(Locale.ROOT),
                                "payload", payload
                        );

                        boolean relayed = CONNECTIONS.publish(target, Map.of(
                                "event", "CALL_SIGNAL",
                                "data", data
                        ));
                        if (!relayed) {
                            throw new IllegalArgumentException("L'autre participant n'est plus joignable.");
                        }

                        yield Map.of("sent", true);
                    }

                    // Sprint 5: group-call lifecycle and authenticated WebRTC signaling.
                    case "GROUP_CALL_START" -> {
                        require(f,4);
                        long conversationId = Long.parseLong(dec(f[2]));
                        Map<String,Object> call = GROUP_CALLS.start(me, conversationId, dec(f[3]));
                        call.put("participants", GROUP_CALLS.joinedUsers(me, ((Number) call.get("callId")).longValue()));
                        Map<String,Object> event = Map.of("event","GROUP_CALL_INVITED","data",call);
                        for (Long recipient : CHAT.activeParticipantIds(me, conversationId)) {
                            if (recipient != me) CONNECTIONS.publish(recipient,event);
                        }
                        yield call;
                    }

                    case "GROUP_CALL_JOIN" -> {
                        require(f,3);
                        long callId = Long.parseLong(dec(f[2]));
                        Map<String,Object> call = GROUP_CALLS.join(me,callId);
                        call.put("participants", GROUP_CALLS.joinedUsers(me, callId));
                        Map<String,Object> event = Map.of("event","GROUP_CALL_PARTICIPANT_JOINED","data",Map.of("call",call,"userId",me));
                        for (Long recipient : GROUP_CALLS.joinedUsers(me,callId)) if (recipient != me) CONNECTIONS.publish(recipient,event);
                        yield call;
                    }

                    case "GROUP_CALL_DECLINE" -> {
                        require(f,3);
                        long callId=Long.parseLong(dec(f[2]));
                        Map<String,Object> declined=GROUP_CALLS.decline(me,callId);
                        long conversationId=GROUP_CALLS.conversationId(me,callId);
                        for(Long recipient:CHAT.activeParticipantIds(me,conversationId)) if(recipient!=me)
                            CONNECTIONS.publish(recipient,Map.of("event","GROUP_CALL_INVITATION_DECLINED","data",declined));
                        yield declined;
                    }

                    case "GROUP_CALL_LEAVE" -> {
                        require(f,3);
                        long callId = Long.parseLong(dec(f[2]));
                        List<Long> recipients = GROUP_CALLS.joinedUsers(me,callId);
                        Map<String,Object> call = GROUP_CALLS.leave(me,callId);
                        Map<String,Object> event = Map.of("event","GROUP_CALL_PARTICIPANT_LEFT","data",Map.of("call",call,"userId",me));
                        for (Long recipient : recipients) if (recipient != me) CONNECTIONS.publish(recipient,event);
                        if ("ENDED".equals(call.get("status"))) publishGroupCallEnded(GROUP_CALLS.invitedUsers(callId), callId);
                        yield call;
                    }

                    case "GROUP_CALL_END" -> {
                        require(f,3);
                        long callId = Long.parseLong(dec(f[2]));
                        List<Long> recipients = new ArrayList<>(GROUP_CALLS.joinedUsers(me,callId));
                        // Read before end(), which clears pending invitations.
                        recipients.addAll(GROUP_CALLS.invitedUsers(callId));
                        Map<String,Object> call = GROUP_CALLS.end(me,callId);
                        Map<String,Object> event = Map.of("event","GROUP_CALL_ENDED","data",call);
                        for (Long recipient : recipients) CONNECTIONS.publish(recipient,event);
                        yield call;
                    }

                    case "GROUP_CALL_SIGNAL" -> {
                        require(f,6);
                        long callId = Long.parseLong(dec(f[2]));
                        long target = Long.parseLong(dec(f[4]));
                        String signalType = dec(f[3]).toUpperCase(Locale.ROOT);
                        String payload = dec(f[5]);
                        if (!Set.of("OFFER","ANSWER","ICE_CANDIDATE").contains(signalType))
                            throw new IllegalArgumentException("Signal WebRTC non pris en charge.");
                        if (payload.isBlank() || payload.length() > 65536) throw new IllegalArgumentException("Signal WebRTC invalide.");
                        List<Long> joined = GROUP_CALLS.joinedUsers(me,callId);
                        if (!GROUP_CALLS.isJoined(me,callId) || !joined.contains(target) || target == me)
                            throw new IllegalArgumentException("Les deux utilisateurs doivent participer à cet appel.");
                        boolean relayed = CONNECTIONS.publish(target,Map.of("event","GROUP_CALL_SIGNAL","data",Map.of(
                                "callId",callId,"fromUserId",me,"signalType",signalType,"payload",payload)));
                        if (!relayed) throw new IllegalArgumentException("Le participant cible n'est plus connecté.");
                        yield Map.of("sent",true);
                    }

                    case "ICE_CONFIG" -> {
                        require(f,4);
                        String callType = dec(f[2]).toUpperCase(Locale.ROOT);
                        long callId = Long.parseLong(dec(f[3]));
                        boolean activeParticipant = switch (callType) {
                            case "GROUP" -> GROUP_CALLS.isJoined(me, callId);
                            case "PRIVATE" -> CALLS.isAcceptedParticipant(me, callId);
                            default -> throw new IllegalArgumentException("Call type must be GROUP or PRIVATE.");
                        };
                        if (!activeParticipant)
                            throw new IllegalArgumentException("Only an active call participant may request TURN credentials.");
                        yield ServerConfig.iceConfig(me);
                    }

                    case "LOGOUT" -> {
                        String token = dec(f[1]);
                        SESSIONS.remove(token);
                        CONNECTIONS.closeToken(token);
                        AUTH.setOnlineStatus(me,"HORS_LIGNE");
                        yield Map.of("message","Signed out.");
                    }

                    default -> throw new IllegalArgumentException("Unknown request.");
                };
            }

            return "OK\t"+enc(JSON.writeValueAsString(result));

        } catch (AttachmentException error) {
            error.printStackTrace();
            return "ERROR\t" + enc(error.getMessage());

        } catch (IllegalArgumentException e) {
            return "ERROR\t"+enc(e.getMessage()==null?"Invalid request.":e.getMessage());

        } catch (Exception e) {
            e.printStackTrace();
            return "ERROR\t"+enc("Server error. Check the server logs.");
        }
    }

    /** Closes the invitation of members who had not answered when the call ended. */
    private static void publishGroupCallEnded(List<Long> recipients, long callId) {
        Map<String,Object> event = Map.of("event","GROUP_CALL_ENDED","data",Map.of("callId",callId));
        for (Long recipient : recipients) CONNECTIONS.publish(recipient,event);
    }

    private static Map<String, Object> attachmentRequest(AttachmentRequest request) throws Exception {
        try {
            return request.execute();
        } catch (AttachmentException error) {
            throw error;
        } catch (SQLException error) {
            throw new AttachmentException("L’accès aux données de la pièce jointe a échoué. Réessayez ultérieurement.", error);
        } catch (AccessDeniedException error) {
            throw new AttachmentException("Le serveur ne peut pas accéder au stockage des fichiers.", error);
        } catch (IOException error) {
            throw new AttachmentException("Le serveur n’a pas pu lire ou enregistrer le fichier. Réessayez ultérieurement.", error);
        }
    }

    @FunctionalInterface
    private interface AttachmentRequest {
        Map<String, Object> execute() throws Exception;
    }

    private static Map<String,Object> account(AuthService.Account a){try{AUTH.setOnlineStatus(a.id(),"EN_LIGNE");}catch(Exception e){throw new IllegalStateException("Could not update account status.",e);}String token=UUID.randomUUID().toString();SESSIONS.put(token,a.id());Map<String,Object> m=new LinkedHashMap<>();m.put("id",a.id());m.put("phone",a.phone());m.put("username",a.username());m.put("displayName",a.displayName());m.put("token",token);return m;}

    private static void require(String[] f,int n){if(f.length!=n)throw new IllegalArgumentException("Invalid request format.");}

    private static String dec(String s){return new String(DEC.decode(s),StandardCharsets.UTF_8);}

    private static String enc(String s){return ENC.encodeToString(s.getBytes(StandardCharsets.UTF_8));}
}
