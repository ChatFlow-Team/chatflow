package com.chaflow.client.controller;

import com.chaflow.client.service.ChatService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import com.chaflow.client.SocketClient;

/** Coordinates opening a direct chat, loading history and sending messages. */
public final class ChatController {
    private final ChatService service;
    public ChatController(ChatService service){this.service=service;}
    public long openDirect(String token,long userId)throws IOException{return service.openDirect(token,userId);}
    public Map<String,Object> createGroup(String token,String name,List<Long> ids)throws IOException{return service.createGroup(token,name,ids);}
    public Map<String,Object> addGroupMember(String token,long conversation,long user)throws IOException{return service.addGroupMember(token,conversation,user);}
    public Map<String,Object> removeGroupMember(String token,long conversation,long user)throws IOException{return service.removeGroupMember(token,conversation,user);}
    public List<Map<String,Object>> groupMembers(String token,long conversation)throws IOException{return service.groupMembers(token,conversation);}
    public Map<String,Object> renameGroup(String token,long conversation,String name)throws IOException{return service.renameGroup(token,conversation,name);}
    public List<Map<String,Object>> friends(String token)throws IOException{return service.friends(token);}
    public List<Map<String,Object>> messages(String token,long conversationId)throws IOException{return service.messages(token,conversationId);}
    public Map<String,Object> sendMessage(String token,long conversationId,String body)throws IOException{return service.sendMessage(token,conversationId,body);}
    /** Uploads a file attachment to a conversation through the chat service. */
    public Map<String,Object> uploadAttachment(String token, long conversationId, String filename,
                                               String contentType, String base64Data) throws IOException {
        return service.uploadAttachment(token, conversationId, filename, contentType, base64Data);
    }
    /** Downloads an attachment after the server has checked conversation membership. */
    public Map<String,Object> downloadAttachment(String token, long blobId) throws IOException {
        return service.downloadAttachment(token, blobId);
    }
    public Map<String,Object> startGroupCall(String token,long conversationId,String type)throws IOException{return service.startGroupCall(token,conversationId,type);}
    public Map<String,Object> joinGroupCall(String token,long callId)throws IOException{return service.joinGroupCall(token,callId);}
    public Map<String,Object> declineGroupCall(String token,long callId)throws IOException{return service.declineGroupCall(token,callId);}
    public Map<String,Object> leaveGroupCall(String token,long callId)throws IOException{return service.leaveGroupCall(token,callId);}
    public Map<String,Object> endGroupCall(String token,long callId)throws IOException{return service.endGroupCall(token,callId);}
    public Map<String,Object> signalGroupCall(String token,long callId,long targetUserId,String type,String payload)throws IOException{return service.signalGroupCall(token,callId,targetUserId,type,payload);}
    public Map<String,Object> iceConfig(String token,long callId,boolean groupCall)throws IOException{return service.iceConfig(token,callId,groupCall);}
    public Map<String,Object> startCall(String token,long receiverId,String type)throws IOException{return service.startCall(token,receiverId,type);}
    public Map<String,Object> acceptCall(String token,long callId)throws IOException{return service.acceptCall(token,callId);}
    public Map<String,Object> rejectCall(String token,long callId)throws IOException{return service.rejectCall(token,callId);}
    public Map<String,Object> endCall(String token,long callId)throws IOException{return service.endCall(token,callId);}
    public Map<String,Object> signalCall(String token,long callId,String type,String payload)throws IOException{return service.signalCall(token,callId,type,payload);}
    public SocketClient.EventConnection listenEvents(String token, Consumer<Map<String,Object>> onEvent, Consumer<Exception> onError){return service.listenEvents(token,onEvent,onError);}
}
