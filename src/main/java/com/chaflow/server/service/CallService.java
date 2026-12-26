package com.chaflow.server.service;

import com.chaflow.server.dao.CallDAO;
import com.chaflow.server.enums.CallSignalType;
import com.chaflow.server.enums.CallStatus;
import com.chaflow.server.enums.CallType;
import com.chaflow.server.model.Call;
import java.sql.SQLException;
import java.util.Map;
import java.util.List;
import java.util.Locale;

/** Call use cases and validation. Media itself is peer-to-peer through WebRTC. */
public final class CallService {
    private final CallDAO dao;
    public CallService(CallDAO dao) { this.dao = dao; }

    public Call start(long caller, long receiver, String type) throws SQLException {
        if (receiver <= 0) throw new IllegalArgumentException("Invalid call recipient.");
        CallType callType;
        try { callType = CallType.valueOf(type == null ? "" : type.toUpperCase()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Call type must be AUDIO or VIDEO."); }
        return dao.create(caller, receiver, callType);
    }
    public Call accept(long actor, long id) throws SQLException { return dao.transition(id, actor, CallStatus.ACCEPTED); }
    public Call reject(long actor, long id) throws SQLException { return dao.transition(id, actor, CallStatus.REJECTED); }
    public Call end(long actor, long id) throws SQLException { return dao.transition(id, actor, CallStatus.ENDED); }
    public long otherParticipant(long actor, long id) throws SQLException { return dao.otherParticipant(id, actor, false); }
    public boolean isAcceptedParticipant(long actor, long id) throws SQLException {
        return dao.isAcceptedParticipant(actor, id);
    }
    public void endAllActive() throws SQLException { dao.endAllActive(); }
    public List<Call> endActiveForUser(long userId) throws SQLException { return dao.endActiveForUser(userId); }
    public void markMissedIfRinging(long callId) throws SQLException { dao.markMissedIfRinging(callId); }
    public long signalTarget(long actor, long id, String type, String payload) throws SQLException {
        try { CallSignalType.valueOf(type == null ? "" : type.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unsupported call signal."); }
        if (payload == null || payload.isBlank() || payload.length() > 65536)
            throw new IllegalArgumentException("Invalid call signal payload.");
        return dao.otherParticipant(id, actor, true);
    }
    public static Map<String,Object> asMap(Call c) {
        return Map.of("callId", c.id(), "callerId", c.callerId(), "receiverId", c.receiverId(),
                "type", c.type().name(), "status", c.status().name(), "createdAt", c.createdAt().toString());
    }
}
