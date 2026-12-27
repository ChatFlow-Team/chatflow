package com.chaflow.client.service;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import com.chaflow.client.SocketClient;

/** Client chat and social use cases; transport details stay in SocketService. */
public final class ChatService {
    private final SocketService socket;
    public ChatService(SocketService socket){this.socket=socket;}
    public List<Map<String,Object>> search(String token,String q)throws IOException{return socket.search(token,q);}
    public Map<String,Object> friendRequest(String token,long id)throws IOException{return socket.friendRequest(token,id);}
    public Map<String,Object> respond(String token,long id,boolean accept)throws IOException{return socket.respond(token,id,accept);}
    public List<Map<String,Object>> friendRequests(String token)throws IOException{return socket.friendRequests(token);}
    public List<Map<String,Object>> friends(String token)throws IOException{return socket.friends(token);}
    public Map<String,Object> removeFriend(String token,long id)throws IOException{return socket.removeFriend(token,id);}
    public List<Map<String,Object>> conversations(String token)throws IOException{return socket.conversations(token);}
    public Map<String,Object> createGroup(String token,String name,List<Long> ids)throws IOException{return socket.createGroup(token,name,ids);}
    public Map<String,Object> addGroupMember(String token,long conversation,long user)throws IOException{return socket.addGroupMember(token,conversation,user);}
    public List<Map<String,Object>> groupMembers(String token,long conversation)throws IOException{return socket.groupMembers(token,conversation);}
    public Map<String,Object> removeGroupMember(String token,long conversation,long user)throws IOException{return socket.removeGroupMember(token,conversation,user);}
    public Map<String,Object> renameGroup(String token,long conversation,String name)throws IOException{return socket.renameGroup(token,conversation,name);}
    public long openDirect(String token,long id)throws IOException{return socket.openDirect(token,id);}
    public List<Map<String,Object>> messages(String token,long id)throws IOException{return socket.messages(token,id);}
    public Map<String,Object> sendMessage(String token,long id,String body)throws IOException{return socket.sendMessage(token,id,body);}
    public Map<String,Object> startGroupCall(String token,long conversationId,String type)throws IOException{return socket.startGroupCall(token,conversationId,type);}
    public Map<String,Object> joinGroupCall(String token,long callId)throws IOException{return socket.joinGroupCall(token,callId);}
    public Map<String,Object> declineGroupCall(String token,long callId)throws IOException{return socket.declineGroupCall(token,callId);}
    public Map<String,Object> leaveGroupCall(String token,long callId)throws IOException{return socket.leaveGroupCall(token,callId);}
    public Map<String,Object> endGroupCall(String token,long callId)throws IOException{return socket.endGroupCall(token,callId);}
    public Map<String,Object> signalGroupCall(String token,long callId,long targetUserId,String type,String payload)throws IOException{return socket.signalGroupCall(token,callId,targetUserId,type,payload);}
    public Map<String,Object> uploadAttachment(String token,long id,String name,String mime,String data)throws IOException{return socket.uploadAttachment(token,id,name,mime,data);}
    public Map<String,Object> downloadAttachment(String token,long blobId)throws IOException{return socket.downloadAttachment(token,blobId);}
    public Map<String,Object> iceConfig(String token,long callId,boolean groupCall)throws IOException{return socket.iceConfig(token,callId,groupCall);}
    public Map<String,Object> startCall(String token,long receiverId,String type)throws IOException{return socket.startCall(token,receiverId,type);}
    public Map<String,Object> acceptCall(String token,long callId)throws IOException{return socket.acceptCall(token,callId);}
    public Map<String,Object> rejectCall(String token,long callId)throws IOException{return socket.rejectCall(token,callId);}
    public Map<String,Object> endCall(String token,long callId)throws IOException{return socket.endCall(token,callId);}
    public Map<String,Object> signalCall(String token,long callId,String type,String payload)throws IOException{return socket.signalCall(token,callId,type,payload);}
    public SocketClient.EventConnection listenEvents(String token, Consumer<Map<String,Object>> onEvent, Consumer<Exception> onError){return socket.listenEvents(token,onEvent,onError);}
}
