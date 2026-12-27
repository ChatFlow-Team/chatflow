package com.chaflow.client.service;

import com.chaflow.client.SocketClient;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** Sole client-side transport adapter. It speaks the existing socket protocol. */
public final class SocketService implements AutoCloseable {
    private final SocketClient transport;
    public SocketService(){this(new SocketClient());}
    public SocketService(SocketClient transport){this.transport=Objects.requireNonNull(transport);}
    public SocketClient.AuthResult login(String phone,String password){return transport.login(phone,password);}
    public SocketClient.AuthResult register(String phone,String username,String name,String password){return transport.register(phone,username,name,password);}
    public void logout(String token) throws IOException {transport.logout(token);}
    public List<Map<String,Object>> search(String token,String q)throws IOException{return transport.search(token,q);}
    public Map<String,Object> friendRequest(String token,long id)throws IOException{return transport.friendRequest(token,id);}
    public Map<String,Object> respond(String token,long id,boolean accept)throws IOException{return transport.respond(token,id,accept);}
    public List<Map<String,Object>> friendRequests(String token)throws IOException{return transport.friendRequests(token);}
    public List<Map<String,Object>> friends(String token)throws IOException{return transport.friends(token);}
    public Map<String,Object> removeFriend(String token,long id)throws IOException{return transport.removeFriend(token,id);}
    public long openDirect(String token,long id)throws IOException{return transport.openDirect(token,id);}
    public List<Map<String,Object>> conversations(String token)throws IOException{return transport.conversations(token);}
    public Map<String,Object> createGroup(String token,String name,List<Long> ids)throws IOException{return transport.createGroup(token,name,ids);}
    public Map<String,Object> addGroupMember(String token,long conversation,long user)throws IOException{return transport.addGroupMember(token,conversation,user);}
    public List<Map<String,Object>> groupMembers(String token,long conversation)throws IOException{return transport.groupMembers(token,conversation);}
    public Map<String,Object> removeGroupMember(String token,long conversation,long user)throws IOException{return transport.removeGroupMember(token,conversation,user);}
    public Map<String,Object> renameGroup(String token,long conversation,String name)throws IOException{return transport.renameGroup(token,conversation,name);}
    public List<Map<String,Object>> messages(String token,long id)throws IOException{return transport.messages(token,id);}
    public Map<String,Object> sendMessage(String token,long id,String body)throws IOException{return transport.sendMessage(token,id,body);}
    public Map<String,Object> uploadAttachment(String token,long id,String name,String mime,String data)throws IOException{return transport.uploadAttachment(token,id,name,mime,data);}
    public Map<String,Object> downloadAttachment(String token,long blobId)throws IOException{return transport.downloadAttachment(token,blobId);}

    public Map<String, Object> startCall(String token, long receiverId, String type) throws IOException {
        return transport.startCall(token, receiverId, type);
    }

    public Map<String, Object> acceptCall(String token, long callId) throws IOException {
        return transport.acceptCall(token, callId);
    }

    public Map<String, Object> rejectCall(String token, long callId) throws IOException {
        return transport.rejectCall(token, callId);
    }

    public Map<String, Object> endCall(String token, long callId) throws IOException {
        return transport.endCall(token, callId);
    }

    public Map<String, Object> signalCall(String token, long callId, String signalType, String payload)
            throws IOException {
        return transport.signalCall(token, callId, signalType, payload);
    }

    // Group-call transport delegates. Keep the same signatures exposed by ChatService.
    public Map<String, Object> startGroupCall(String token, long conversationId, String type)
            throws IOException {
        return transport.startGroupCall(token, conversationId, type);
    }

    public Map<String, Object> joinGroupCall(String token, long callId) throws IOException {
        return transport.joinGroupCall(token, callId);
    }

    public Map<String, Object> declineGroupCall(String token, long callId) throws IOException {
        return transport.declineGroupCall(token, callId);
    }

    public Map<String, Object> leaveGroupCall(String token, long callId) throws IOException {
        return transport.leaveGroupCall(token, callId);
    }

    public Map<String, Object> endGroupCall(String token, long callId) throws IOException {
        return transport.endGroupCall(token, callId);
    }

    public Map<String, Object> signalGroupCall(String token, long callId, long targetUserId,
                                               String signalType, String payload) throws IOException {
        return transport.signalGroupCall(token, callId, targetUserId, signalType, payload);
    }

    public Map<String,Object> iceConfig(String token,long callId,boolean groupCall)throws IOException{return transport.iceConfig(token,callId,groupCall);}
    @Override public void close(){transport.close();}
    public SocketClient.EventConnection listenEvents(String token, Consumer<Map<String,Object>> onEvent, Consumer<Exception> onError){return transport.listenEvents(token,onEvent,onError);}
}
