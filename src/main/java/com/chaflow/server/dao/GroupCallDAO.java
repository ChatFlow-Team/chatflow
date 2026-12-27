package com.chaflow.server.dao;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Persistence and authorization for group calls (maximum ten active participants). */
public final class GroupCallDAO {
    public static final int MAX_PARTICIPANTS = 10;
    private final DataSource dataSource;
    public GroupCallDAO(DataSource dataSource) { this.dataSource = Objects.requireNonNull(dataSource); }

    public Map<String,Object> start(long actor, long conversationId, String type) throws SQLException {
        validateType(type);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                requireGroupMember(c, conversationId, actor);
                try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended('chatflow-group:' || ?::text, 0))")) {
                    lock.setLong(1, conversationId); lock.execute();
                }
                try (PreparedStatement p = c.prepareStatement("""
                        SELECT 1 FROM chatflow.group_calls WHERE conversation_id=? AND status IN ('RINGING','ACTIVE') FOR UPDATE
                        """)) {
                    p.setLong(1, conversationId);
                    try (ResultSet r = p.executeQuery()) { if (r.next()) throw new IllegalArgumentException("Un appel est déjà actif dans ce groupe."); }
                }
                long id;
                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO chatflow.group_calls(conversation_id,created_by,call_type,status)
                        VALUES(?,?,?,'RINGING') RETURNING id
                        """)) {
                    p.setLong(1, conversationId); p.setLong(2, actor); p.setString(3, type.toUpperCase(Locale.ROOT));
                    try (ResultSet r = p.executeQuery()) { r.next(); id = r.getLong(1); }
                }
                try (PreparedStatement p = c.prepareStatement("""
                        INSERT INTO chatflow.group_call_participants(call_id,user_id,status)
                        SELECT ?,id_utilisateur,CASE WHEN id_utilisateur=? THEN 'JOINED' ELSE 'INVITED' END
                        FROM chatflow.participant WHERE id_conversation=? AND date_sortie IS NULL
                        """)) {
                    p.setLong(1,id); p.setLong(2,actor); p.setLong(3,conversationId); p.executeUpdate();
                }
                Map<String,Object> result = getCall(c,id,actor);
                c.commit(); return result;
            } catch (Exception e) { c.rollback(); if (e instanceof SQLException s) throw s; if (e instanceof RuntimeException r) throw r; throw new SQLException(e); }
        }
    }

    /** Invites a newly added group member into the group's currently active call, if the actor is joined. */
    public Map<String,Object> inviteNewMember(long actor, long conversationId, long target) throws SQLException {
        try (Connection c=dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                long callId = -1;
                try (PreparedStatement p=c.prepareStatement("SELECT gc.id FROM chatflow.group_calls gc JOIN chatflow.group_call_participants p ON p.call_id=gc.id WHERE gc.conversation_id=? AND gc.status IN ('RINGING','ACTIVE') AND p.user_id=? AND p.status='JOINED' ORDER BY gc.id DESC LIMIT 1 FOR UPDATE OF gc")) {
                    p.setLong(1,conversationId); p.setLong(2,actor);
                    try (ResultSet r=p.executeQuery()) { if (r.next()) callId=r.getLong(1); }
                }
                if (callId < 0) { c.commit(); return null; }
                requireGroupMember(c,conversationId,target);
                try (PreparedStatement p=c.prepareStatement("SELECT status FROM chatflow.group_call_participants WHERE call_id=? AND user_id=? FOR UPDATE")) {
                    p.setLong(1,callId); p.setLong(2,target);
                    try (ResultSet r=p.executeQuery()) {
                        if (r.next()) {
                            String current = r.getString(1);
                            if ("JOINED".equals(current) || "INVITED".equals(current)) { Map<String,Object> existing=getCall(c,callId,target); c.commit(); return existing; }
                        }
                    }
                }
                try (PreparedStatement p=c.prepareStatement("SELECT count(*) FROM chatflow.group_call_participants WHERE call_id=? AND status IN ('JOINED','INVITED')")) {
                    p.setLong(1,callId); try (ResultSet r=p.executeQuery()) { r.next(); if (r.getInt(1)>=MAX_PARTICIPANTS) throw new IllegalArgumentException("L'appel est complet (10 participants maximum)."); }
                }
                try (PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.group_call_participants(call_id,user_id,status) VALUES(?,?,'INVITED') ON CONFLICT(call_id,user_id) DO UPDATE SET status='INVITED',invited_at=CURRENT_TIMESTAMP,joined_at=NULL,left_at=NULL")) {
                    p.setLong(1,callId); p.setLong(2,target); p.executeUpdate();
                }
                Map<String,Object> invitation=getCall(c,callId,target);
                c.commit(); return invitation;
            } catch (Exception error) {
                c.rollback(); if (error instanceof SQLException sql) throw sql;
                if (error instanceof RuntimeException runtime) throw runtime; throw new SQLException(error);
            }
        }
    }

    public Map<String,Object> join(long actor, long callId) throws SQLException {
        try (Connection c=dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String,Object> call = lockCall(c,callId);
                if (!"RINGING".equals(call.get("status")) && !"ACTIVE".equals(call.get("status"))) throw new IllegalArgumentException("Cet appel de groupe est terminé.");
                requireGroupMember(c, ((Number)call.get("conversationId")).longValue(), actor);
                try (PreparedStatement p=c.prepareStatement("SELECT status FROM chatflow.group_call_participants WHERE call_id=? AND user_id=? FOR UPDATE")) {
                    p.setLong(1,callId); p.setLong(2,actor);
                    try (ResultSet r=p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("Vous n'êtes pas invité à cet appel.");
                        if ("JOINED".equals(r.getString(1))) { Map<String,Object> existing=getCall(c,callId,actor); c.commit(); return existing; }
                    }
                }
                try (PreparedStatement p=c.prepareStatement("SELECT count(*) FROM chatflow.group_call_participants WHERE call_id=? AND status='JOINED'")) {
                    p.setLong(1,callId); try(ResultSet r=p.executeQuery()){r.next(); if(r.getInt(1)>=MAX_PARTICIPANTS) throw new IllegalArgumentException("Cet appel a atteint sa limite de 10 participants.");}
                }
                try (PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_call_participants SET status='JOINED',joined_at=CURRENT_TIMESTAMP,left_at=NULL WHERE call_id=? AND user_id=?")) { p.setLong(1,callId);p.setLong(2,actor); if(p.executeUpdate()!=1) throw new IllegalArgumentException("Invitation introuvable."); }
                try (PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_calls SET status='ACTIVE',started_at=COALESCE(started_at,CURRENT_TIMESTAMP) WHERE id=?")) {p.setLong(1,callId);p.executeUpdate();}
                Map<String,Object> result=getCall(c,callId,actor); c.commit(); return result;
            } catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException r)throw r;throw new SQLException(e);}
        }
    }

    public Map<String,Object> leave(long actor,long callId) throws SQLException {
        try(Connection c=dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                lockCall(c,callId);
                try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_call_participants SET status='LEFT',left_at=CURRENT_TIMESTAMP WHERE call_id=? AND user_id=? AND status='JOINED'")) {p.setLong(1,callId);p.setLong(2,actor);if(p.executeUpdate()!=1)throw new IllegalArgumentException("Vous ne participez pas à cet appel.");}
                int remaining;
                try(PreparedStatement p=c.prepareStatement("SELECT count(*) FROM chatflow.group_call_participants WHERE call_id=? AND status='JOINED'")){p.setLong(1,callId);try(ResultSet r=p.executeQuery()){r.next();remaining=r.getInt(1);}}
                if(remaining==0) try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_calls SET status='ENDED',ended_at=CURRENT_TIMESTAMP WHERE id=?")){p.setLong(1,callId);p.executeUpdate();}
                Map<String,Object> result=getCall(c,callId,actor);c.commit();return result;
            }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException r)throw r;throw new SQLException(e);}
        }
    }


    public Map<String,Object> decline(long actor,long callId) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_call_participants SET status='DECLINED',left_at=CURRENT_TIMESTAMP WHERE call_id=? AND user_id=? AND status='INVITED' RETURNING call_id")) {
            p.setLong(1,callId);p.setLong(2,actor);
            try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("Invitation introuvable ou déjà traitée.");}
            return Map.of("callId",callId,"userId",actor,"status","DECLINED");
        }
    }

    /** Marks a disconnected member as left and closes calls with no remaining joined users. */
    public List<Map<String,Object>> leaveAllForUser(long userId) throws SQLException {
        List<Map<String,Object>> changed=new ArrayList<>();
        try(Connection c=dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock the calls first, as leave() does. Otherwise two simultaneous disconnects each
                // count the other as still joined and the call stays active with nobody in it.
                try(PreparedStatement p=c.prepareStatement("SELECT gc.id FROM chatflow.group_calls gc JOIN chatflow.group_call_participants p ON p.call_id=gc.id WHERE p.user_id=? AND p.status='JOINED' ORDER BY gc.id FOR UPDATE OF gc")) {
                    p.setLong(1,userId);p.executeQuery().close();
                }
                List<Long> calls=new ArrayList<>();
                try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_call_participants SET status='LEFT',left_at=CURRENT_TIMESTAMP WHERE user_id=? AND status='JOINED' RETURNING call_id")) {
                    p.setLong(1,userId);try(ResultSet r=p.executeQuery()){while(r.next())calls.add(r.getLong(1));}
                }
                for(long id:calls) {
                    int count;
                    try(PreparedStatement p=c.prepareStatement("SELECT count(*) FROM chatflow.group_call_participants WHERE call_id=? AND status='JOINED'")){p.setLong(1,id);try(ResultSet r=p.executeQuery()){r.next();count=r.getInt(1);}}
                    if(count==0)try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_calls SET status='ENDED',ended_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('RINGING','ACTIVE')")){p.setLong(1,id);p.executeUpdate();}
                    changed.add(Map.of("callId",id,"userId",userId,"remainingParticipants",count));
                }
                c.commit();return changed;
            }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException r)throw r;throw new SQLException(e);}
        }
    }

    public Map<String,Object> end(long actor,long callId) throws SQLException {
        try(Connection c=dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                Map<String,Object> call=lockCall(c,callId);
                if(((Number)call.get("createdBy")).longValue()!=actor) throw new IllegalArgumentException("Seul l'organisateur peut terminer l'appel pour tous.");
                try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_calls SET status='ENDED',ended_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('RINGING','ACTIVE')")){p.setLong(1,callId);p.executeUpdate();}
                try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.group_call_participants SET status='LEFT',left_at=CURRENT_TIMESTAMP WHERE call_id=? AND status IN ('JOINED','INVITED')")){p.setLong(1,callId);p.executeUpdate();}
                Map<String,Object> result=getCall(c,callId,actor);c.commit();return result;
            }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException r)throw r;throw new SQLException(e);}
        }
    }

    /** Members invited to a call who have neither joined nor declined. */
    public List<Long> invitedUsers(long callId) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement("SELECT user_id FROM chatflow.group_call_participants WHERE call_id=? AND status='INVITED'")) {
            p.setLong(1,callId);List<Long> ids=new ArrayList<>();try(ResultSet r=p.executeQuery()){while(r.next())ids.add(r.getLong(1));}return ids;
        }
    }

    /** Ends every unfinished group call; used when the server starts. */
    public void endAllActive() throws SQLException {
        try(Connection c=dataSource.getConnection();Statement s=c.createStatement()) {
            c.setAutoCommit(false);
            s.executeUpdate("UPDATE chatflow.group_calls SET status='ENDED',ended_at=CURRENT_TIMESTAMP WHERE status IN ('RINGING','ACTIVE')");
            s.executeUpdate("UPDATE chatflow.group_call_participants SET status='LEFT',left_at=CURRENT_TIMESTAMP WHERE status IN ('JOINED','INVITED')");
            c.commit();
        }
    }

    public List<Long> joinedUsers(long actor,long callId) throws SQLException {
        try(Connection c=dataSource.getConnection()) {
            Map<String,Object> call=getCall(c,callId,actor);
            if(!"ACTIVE".equals(call.get("status")) && !"RINGING".equals(call.get("status"))) throw new IllegalArgumentException("Appel terminé.");
            List<Long> ids=new ArrayList<>();try(PreparedStatement p=c.prepareStatement("SELECT user_id FROM chatflow.group_call_participants WHERE call_id=? AND status='JOINED' ORDER BY joined_at,user_id")){p.setLong(1,callId);try(ResultSet r=p.executeQuery()){while(r.next())ids.add(r.getLong(1));}}return ids;
        }
    }

    public long conversationId(long actor,long callId) throws SQLException { try(Connection c=dataSource.getConnection()){return ((Number)getCall(c,callId,actor).get("conversationId")).longValue();} }
    public boolean isJoined(long actor,long callId) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement("""
                SELECT 1 FROM chatflow.group_call_participants p
                JOIN chatflow.group_calls gc ON gc.id=p.call_id
                WHERE p.call_id=? AND p.user_id=? AND p.status='JOINED' AND gc.status IN ('RINGING','ACTIVE')
                """)) {
            p.setLong(1,callId);p.setLong(2,actor);
            try(ResultSet r=p.executeQuery()){return r.next();}
        }
    }

    private static void validateType(String type){if(type==null||!(type.equalsIgnoreCase("AUDIO")||type.equalsIgnoreCase("VIDEO")))throw new IllegalArgumentException("Le type d'appel doit être AUDIO ou VIDEO.");}
    private static void requireGroupMember(Connection c,long conversation,long user)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM chatflow.conversation c JOIN chatflow.participant p ON p.id_conversation=c.id_conversation WHERE c.id_conversation=? AND c.nature='GROUPE' AND p.id_utilisateur=? AND p.date_sortie IS NULL")){p.setLong(1,conversation);p.setLong(2,user);try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("Une conversation de groupe active est requise.");}}
    }
    private static Map<String,Object> lockCall(Connection c,long id)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("SELECT id,conversation_id,created_by,call_type,status,created_at,started_at,ended_at FROM chatflow.group_calls WHERE id=? FOR UPDATE")){p.setLong(1,id);try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("Appel de groupe introuvable.");return map(r);}}
    }
    private static Map<String,Object> getCall(Connection c,long id,long actor)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("SELECT gc.id,gc.conversation_id,gc.created_by,gc.call_type,gc.status,gc.created_at,gc.started_at,gc.ended_at,gcp.status participant_status FROM chatflow.group_calls gc JOIN chatflow.group_call_participants gcp ON gcp.call_id=gc.id AND gcp.user_id=? WHERE gc.id=?")){
            p.setLong(1,actor);p.setLong(2,id);
            try(ResultSet r=p.executeQuery()){
                if(!r.next())throw new IllegalArgumentException("Vous n'êtes pas autorisé à accéder à cet appel.");
                Map<String,Object> m=map(r);m.put("participantStatus",r.getString("participant_status"));
                try(PreparedStatement count=c.prepareStatement("SELECT count(*) FROM chatflow.group_call_participants WHERE call_id=? AND status='JOINED'")){
                    count.setLong(1,id);try(ResultSet cr=count.executeQuery()){cr.next();m.put("participantCount",cr.getInt(1));}
                }
                return m;
            }
        }
    }
    private static Map<String,Object> map(ResultSet r)throws SQLException{Map<String,Object> m=new LinkedHashMap<>();m.put("callId",r.getLong("id"));m.put("conversationId",r.getLong("conversation_id"));m.put("createdBy",r.getLong("created_by"));m.put("type",r.getString("call_type"));m.put("status",r.getString("status"));m.put("createdAt",r.getTimestamp("created_at").toInstant().toString());return m;}
}
