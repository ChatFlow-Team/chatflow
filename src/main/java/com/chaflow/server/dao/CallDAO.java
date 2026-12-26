package com.chaflow.server.dao;

import com.chaflow.server.enums.CallStatus;
import com.chaflow.server.enums.CallType;
import com.chaflow.server.model.Call;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.Optional;
import java.util.ArrayList;
import java.util.List;

/** Persistence and participant authorization for one-to-one calls. */
public final class CallDAO {
    private final DataSource dataSource;

    public CallDAO(DataSource dataSource) { this.dataSource = dataSource; }

    public Call create(long callerId, long receiverId, CallType type) throws SQLException {
        if (callerId == receiverId) throw new IllegalArgumentException("You cannot call yourself.");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement p = c.prepareStatement("SELECT 1 FROM chatflow.utilisateur WHERE id_utilisateur=?")) {
                    p.setLong(1, receiverId);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("The user does not exist.");
                    }
                }
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT 1 FROM chatflow.conversation conv
                        JOIN chatflow.participant a ON a.id_conversation=conv.id_conversation
                          AND a.id_utilisateur=? AND a.date_sortie IS NULL
                        JOIN chatflow.participant b ON b.id_conversation=conv.id_conversation
                          AND b.id_utilisateur=? AND b.date_sortie IS NULL
                        WHERE conv.nature='PRIVEE'
                        LIMIT 1
                        """)) {
                    p.setLong(1, callerId); p.setLong(2, receiverId);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("A private conversation with this user is required before calling.");
                    }
                }
                // Lock each user in a stable order so concurrent calls A-B and A-C cannot overlap.
                long firstUser = Math.min(callerId, receiverId);
                long secondUser = Math.max(callerId, receiverId);
                try (PreparedStatement p = c.prepareStatement(
                        "SELECT pg_advisory_xact_lock(hashtextextended('chatflow-user:' || ?::text, 0))")) {
                    p.setLong(1, firstUser); p.execute();
                    p.setLong(1, secondUser); p.execute();
                }
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT 1 FROM chatflow.calls
                        WHERE status IN ('RINGING','ACCEPTED')
                          AND (caller_id IN (?,?) OR receiver_id IN (?,?))
                        LIMIT 1
                        """)) {
                    p.setLong(1, callerId); p.setLong(2, receiverId);
                    p.setLong(3, callerId); p.setLong(4, receiverId);
                    try (ResultSet r = p.executeQuery()) {
                        if (r.next()) throw new IllegalArgumentException("One of the users is already in a call.");
                    }
                }
                Call call;
                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO chatflow.calls(caller_id,receiver_id,call_type,status)
                        VALUES(?,?,?,'RINGING') RETURNING id,caller_id,receiver_id,call_type,status,created_at,answered_at,ended_at
                        """)) {
                    p.setLong(1, callerId); p.setLong(2, receiverId); p.setString(3, type.name());
                    try (ResultSet r = p.executeQuery()) { r.next(); call = map(r); }
                }
                c.commit();
                return call;
            } catch (Exception e) {
                c.rollback();
                if (e instanceof SQLException sql) throw sql;
                if (e instanceof RuntimeException runtime) throw runtime;
                throw new SQLException(e);
            }
        }
    }

    public Call transition(long callId, long actorId, CallStatus target) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                Call current = findForUpdate(c, callId).orElseThrow(() -> new IllegalArgumentException("Call not found."));
                if (actorId != current.callerId() && actorId != current.receiverId())
                    throw new IllegalArgumentException("You are not a participant in this call.");
                boolean allowed = switch (target) {
                    case ACCEPTED, REJECTED -> actorId == current.receiverId() && current.status() == CallStatus.RINGING;
                    case ENDED -> current.status() == CallStatus.RINGING || current.status() == CallStatus.ACCEPTED;
                    default -> false;
                };
                if (!allowed) throw new IllegalArgumentException("This call action is not allowed in its current state.");
                String sql = target == CallStatus.ACCEPTED
                        ? "UPDATE chatflow.calls SET status='ACCEPTED',answered_at=CURRENT_TIMESTAMP WHERE id=? RETURNING id,caller_id,receiver_id,call_type,status,created_at,answered_at,ended_at"
                        : "UPDATE chatflow.calls SET status=?,ended_at=CURRENT_TIMESTAMP WHERE id=? RETURNING id,caller_id,receiver_id,call_type,status,created_at,answered_at,ended_at";
                Call updated;
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    if (target == CallStatus.ACCEPTED) p.setLong(1, callId);
                    else { p.setString(1, target == CallStatus.ENDED && current.status() == CallStatus.RINGING ? "MISSED" : target.name()); p.setLong(2, callId); }
                    try (ResultSet r = p.executeQuery()) { r.next(); updated = map(r); }
                }
                c.commit();
                return updated;
            } catch (Exception e) {
                c.rollback();
                if (e instanceof SQLException sql) throw sql;
                if (e instanceof RuntimeException runtime) throw runtime;
                throw new SQLException(e);
            }
        }
    }

    public void markMissedIfRinging(long callId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement("""
                UPDATE chatflow.calls SET status='MISSED', ended_at=CURRENT_TIMESTAMP
                WHERE id=? AND status='RINGING'
                """)) {
            p.setLong(1, callId);
            p.executeUpdate();
        }
    }

    /** Ends every unfinished private call; used when the server starts. */
    public void endAllActive() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("""
                    UPDATE chatflow.calls
                    SET status=CASE WHEN status='RINGING' THEN 'MISSED' ELSE 'ENDED' END,
                        ended_at=CURRENT_TIMESTAMP
                    WHERE status IN ('RINGING','ACCEPTED')
                    """);
        }
    }

    public List<Call> endActiveForUser(long userId) throws SQLException {
        List<Call> ended = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement("""
                UPDATE chatflow.calls
                SET status=CASE WHEN status='RINGING' THEN 'MISSED' ELSE 'ENDED' END,
                    ended_at=CURRENT_TIMESTAMP
                WHERE status IN ('RINGING','ACCEPTED') AND (caller_id=? OR receiver_id=?)
                RETURNING id,caller_id,receiver_id,call_type,status,created_at,answered_at,ended_at
                """)) {
            p.setLong(1, userId); p.setLong(2, userId);
            try (ResultSet r = p.executeQuery()) { while (r.next()) ended.add(map(r)); }
        }
        return ended;
    }

    public long otherParticipant(long callId, long actorId, boolean requireAccepted) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement p = c.prepareStatement("SELECT caller_id,receiver_id,status FROM chatflow.calls WHERE id=?")) {
            p.setLong(1, callId);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException("Call not found.");
                long caller = r.getLong(1), receiver = r.getLong(2);
                if (actorId != caller && actorId != receiver)
                    throw new IllegalArgumentException("You are not a participant in this call.");
                if (requireAccepted && !CallStatus.ACCEPTED.name().equals(r.getString(3)))
                    throw new IllegalArgumentException("Call signaling is only allowed after acceptance.");
                return actorId == caller ? receiver : caller;
            }
        }
    }

    public boolean isAcceptedParticipant(long actorId, long callId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement("""
                SELECT 1 FROM chatflow.calls
                WHERE id=? AND status='ACCEPTED' AND (caller_id=? OR receiver_id=?)
                """)) {
            p.setLong(1, callId);
            p.setLong(2, actorId);
            p.setLong(3, actorId);
            try (ResultSet r = p.executeQuery()) { return r.next(); }
        }
    }

    private Optional<Call> findForUpdate(Connection c, long id) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT id,caller_id,receiver_id,call_type,status,created_at,answered_at,ended_at FROM chatflow.calls WHERE id=? FOR UPDATE")) {
            p.setLong(1, id);
            try (ResultSet r = p.executeQuery()) { return r.next() ? Optional.of(map(r)) : Optional.empty(); }
        }
    }

    private static Call map(ResultSet r) throws SQLException {
        Timestamp created = r.getTimestamp("created_at"), answered = r.getTimestamp("answered_at"), ended = r.getTimestamp("ended_at");
        return new Call(r.getLong("id"), r.getLong("caller_id"), r.getLong("receiver_id"),
                CallType.valueOf(r.getString("call_type")), CallStatus.valueOf(r.getString("status")),
                created.toInstant(), answered == null ? null : answered.toInstant(), ended == null ? null : ended.toInstant());
    }
}

