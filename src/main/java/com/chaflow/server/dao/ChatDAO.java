package com.chaflow.server.dao;

import javax.sql.DataSource;

import java.sql.*;
import java.util.*;

/** Transactional application operations for discovery, friends and direct messaging. */
public final class ChatDAO {
    private final DataSource dataSource;
    public ChatDAO(DataSource dataSource) { this.dataSource = Objects.requireNonNull(dataSource, "dataSource"); }
    public List<Map<String,Object>> searchUsers(long me, String query) throws SQLException {
        String q = query == null ? "" : query.trim();
        if (q.length() < 2) throw new IllegalArgumentException("Enter at least 2 characters to search.");
        String sql = """
            SELECT u.id_utilisateur,u.pseudo,u.nom_affiche,u.numero_telephone,u.statut,
                   EXISTS(SELECT 1 FROM chatflow.friendship f WHERE f.user_low=LEAST(?,u.id_utilisateur) AND f.user_high=GREATEST(?,u.id_utilisateur)) AS is_friend,
                   (SELECT fr.status FROM chatflow.friend_request fr WHERE fr.user_low=LEAST(?,u.id_utilisateur) AND fr.user_high=GREATEST(?,u.id_utilisateur) AND fr.status='PENDING' LIMIT 1) AS pending_status,
                   (SELECT fr.requester_id FROM chatflow.friend_request fr WHERE fr.user_low=LEAST(?,u.id_utilisateur) AND fr.user_high=GREATEST(?,u.id_utilisateur) AND fr.status='PENDING' LIMIT 1) AS pending_requester
            FROM chatflow.utilisateur u
            WHERE u.id_utilisateur<>? AND (LOWER(u.pseudo) LIKE LOWER(?) OR LOWER(u.nom_affiche) LIKE LOWER(?) OR u.numero_telephone LIKE ?)
            ORDER BY u.nom_affiche LIMIT 30
            """;
        List<Map<String,Object>> out = new ArrayList<>();
        try (Connection c=dataSource.getConnection(); PreparedStatement p=c.prepareStatement(sql)) {
            for(int i=1;i<=6;i++) p.setLong(i,me); p.setLong(7,me);
            String like="%"+q+"%"; p.setString(8,like); p.setString(9,like); p.setString(10,like);
            try(ResultSet r=p.executeQuery()){while(r.next()){
                Map<String,Object> m=user(r); m.put("isFriend",r.getBoolean("is_friend"));
                m.put("pendingStatus",r.getString("pending_status"));
                long requester=r.getLong("pending_requester"); m.put("pendingRequester",r.wasNull()?null:requester); out.add(m);
            }}
        } return out;
    }

    public Map<String,Object> sendFriendRequest(long me,long target) throws SQLException {
        if(me==target) throw new IllegalArgumentException("You cannot add yourself.");
        try(Connection c=dataSource.getConnection()){
            c.setAutoCommit(false);
            try {
                if(friendshipExists(c,me,target)) throw new IllegalArgumentException("You are already friends.");
                try(PreparedStatement p=c.prepareStatement("SELECT id_request,requester_id,recipient_id FROM chatflow.friend_request WHERE user_low=LEAST(?,?) AND user_high=GREATEST(?,?) AND status='PENDING' FOR UPDATE")){
                    p.setLong(1,me);p.setLong(2,target);p.setLong(3,me);p.setLong(4,target);
                    try(ResultSet r=p.executeQuery()){if(r.next()){
                        long requester=r.getLong("requester_id"), id=r.getLong("id_request");
                        if(requester==target){acceptFriendRequest(c,id,me);c.commit();return Map.of("status","ACCEPTED","message","Incoming request accepted.");}
                        throw new IllegalArgumentException("A friend request is already pending.");
                    }}
                }
                try(PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.friend_request(requester_id,recipient_id) VALUES(?,?) RETURNING id_request")){
                    p.setLong(1,me);p.setLong(2,target);try(ResultSet r=p.executeQuery()){r.next();long id=r.getLong(1);c.commit();return Map.of("status","PENDING","requestId",id,"message","Friend request sent.");}
                }
            }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException re)throw re;throw new SQLException(e);}
        }
    }

    public void respondFriendRequest(long me,long requestId,boolean accept) throws SQLException {
        try(Connection c=dataSource.getConnection()){
            c.setAutoCommit(false);
            try{acceptOrReject(c,me,requestId,accept);c.commit();}
            catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException re)throw re;throw new SQLException(e);}
        }
    }
    private void acceptOrReject(Connection c,long me,long id,boolean accept)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("SELECT requester_id,recipient_id FROM chatflow.friend_request WHERE id_request=? AND status='PENDING' FOR UPDATE")){
            p.setLong(1,id);try(ResultSet r=p.executeQuery()){
                if(!r.next()||r.getLong("recipient_id")!=me)throw new IllegalArgumentException("Friend request not found.");
                long from=r.getLong("requester_id");
                try(PreparedStatement u=c.prepareStatement("UPDATE chatflow.friend_request SET status=?,responded_at=CURRENT_TIMESTAMP WHERE id_request=?")){u.setString(1,accept?"ACCEPTED":"REJECTED");u.setLong(2,id);u.executeUpdate();}
                if(accept)try(PreparedStatement f=c.prepareStatement("INSERT INTO chatflow.friendship(user_low,user_high) VALUES(LEAST(?,?),GREATEST(?,?)) ON CONFLICT DO NOTHING")){f.setLong(1,me);f.setLong(2,from);f.setLong(3,me);f.setLong(4,from);f.executeUpdate();}
            }
        }
    }
    private void acceptFriendRequest(Connection c,long id,long me)throws SQLException{acceptOrReject(c,me,id,true);}

    public List<Map<String,Object>> friendRequests(long me) throws SQLException {
        String sql="SELECT fr.id_request,u.id_utilisateur,u.pseudo,u.nom_affiche,u.numero_telephone,fr.created_at FROM chatflow.friend_request fr JOIN chatflow.utilisateur u ON u.id_utilisateur=fr.requester_id WHERE fr.recipient_id=? AND fr.status='PENDING' ORDER BY fr.created_at DESC";
        List<Map<String,Object>> out=new ArrayList<>();try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement(sql)){p.setLong(1,me);try(ResultSet r=p.executeQuery()){while(r.next()){Map<String,Object> m=new LinkedHashMap<>();m.put("requestId",r.getLong(1));m.put("id",r.getLong(2));m.put("username",r.getString(3));m.put("displayName",r.getString(4));m.put("phone",r.getString(5));m.put("createdAt",r.getTimestamp(6).toInstant().toString());out.add(m);}}}return out;
    }
    public void removeFriend(long me,long other) throws SQLException {
        if(me==other) throw new IllegalArgumentException("Invalid friend.");
        try(Connection c=dataSource.getConnection(); PreparedStatement p=c.prepareStatement(
                "DELETE FROM chatflow.friendship WHERE user_low=LEAST(?,?) AND user_high=GREATEST(?,?)")) {
            p.setLong(1,me);p.setLong(2,other);p.setLong(3,me);p.setLong(4,other);
            if(p.executeUpdate()==0) throw new IllegalArgumentException("Friendship not found.");
        }
    }

    public List<Map<String,Object>> friends(long me) throws SQLException {
        String sql="SELECT u.id_utilisateur,u.pseudo,u.nom_affiche,u.numero_telephone,u.statut FROM chatflow.friendship f JOIN chatflow.utilisateur u ON u.id_utilisateur=CASE WHEN f.user_low=? THEN f.user_high ELSE f.user_low END WHERE f.user_low=? OR f.user_high=? ORDER BY u.nom_affiche";
        List<Map<String,Object>> out=new ArrayList<>();try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement(sql)){p.setLong(1,me);p.setLong(2,me);p.setLong(3,me);try(ResultSet r=p.executeQuery()){while(r.next())out.add(user(r));}}return out;
    }

    public long openDirectConversation(long me,long other) throws SQLException {
        if(me==other)throw new IllegalArgumentException("You cannot start a conversation with yourself.");
        try(Connection c=dataSource.getConnection()){
            c.setAutoCommit(false);
            try{
                try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM chatflow.utilisateur WHERE id_utilisateur=?")){p.setLong(1,other);try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("This ChatFlow account does not exist.");}}
                long low=Math.min(me,other),high=Math.max(me,other),conversationId;
                try(PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.conversation AS existing(nature,direct_user_low,direct_user_high) VALUES('PRIVEE',?,?) ON CONFLICT (direct_user_low,direct_user_high) WHERE nature='PRIVEE' AND direct_user_low IS NOT NULL AND direct_user_high IS NOT NULL DO UPDATE SET derniere_activite=existing.derniere_activite RETURNING id_conversation")){
                    p.setLong(1,low);p.setLong(2,high);try(ResultSet r=p.executeQuery()){r.next();conversationId=r.getLong(1);}
                }
                addParticipant(c,me,conversationId);addParticipant(c,other,conversationId);c.commit();return conversationId;
            }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException re)throw re;throw new SQLException(e);}
        }
    }
    private void addParticipant(Connection c,long user,long conversation)throws SQLException{
        try(PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.participant(id_utilisateur,id_conversation) VALUES(?,?) ON CONFLICT(id_utilisateur,id_conversation) DO UPDATE SET date_sortie=NULL")){p.setLong(1,user);p.setLong(2,conversation);p.executeUpdate();}
    }
    public List<Map<String,Object>> conversations(long me)throws SQLException{
        String sql="""
          SELECT c.id_conversation,c.nature,c.derniere_activite,
                 CASE WHEN c.nature='GROUPE' THEN NULL ELSE u.id_utilisateur END AS other_id,
                 CASE WHEN c.nature='GROUPE' THEN NULL ELSE u.pseudo END AS pseudo,
                 CASE WHEN c.nature='GROUPE' THEN COALESCE(c.group_name, 'Groupe ' || c.id_conversation) ELSE u.nom_affiche END AS nom_affiche,
                 CASE WHEN c.nature='GROUPE' THEN NULL ELSE u.numero_telephone END AS numero_telephone,
                 CASE WHEN c.nature='GROUPE' THEN 'GROUPE' ELSE u.statut END AS statut,
                 (SELECT m.contenu FROM chatflow.message m WHERE m.id_conversation=c.id_conversation AND m.supprime_le IS NULL ORDER BY m.envoye_le DESC,m.id_message DESC LIMIT 1) AS last_message,
                 (SELECT COUNT(*) FROM chatflow.message_destinataire md JOIN chatflow.message um ON um.id_message=md.id_message
                  WHERE md.id_destinataire=? AND um.id_conversation=c.id_conversation AND md.statut <> 'LU') AS unread_count
          FROM chatflow.participant mine JOIN chatflow.conversation c ON c.id_conversation=mine.id_conversation
          LEFT JOIN chatflow.participant op ON c.nature='PRIVEE' AND op.id_conversation=c.id_conversation AND op.id_utilisateur<>? AND op.date_sortie IS NULL
          LEFT JOIN chatflow.utilisateur u ON u.id_utilisateur=op.id_utilisateur
          WHERE mine.id_utilisateur=? AND mine.date_sortie IS NULL
          ORDER BY c.derniere_activite DESC,c.id_conversation DESC
          """;
        List<Map<String,Object>> out=new ArrayList<>();try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement(sql)){p.setLong(1,me);p.setLong(2,me);p.setLong(3,me);try(ResultSet r=p.executeQuery()){while(r.next()){Map<String,Object> m=new LinkedHashMap<>();m.put("id",r.getLong("id_conversation"));m.put("nature",r.getString("nature"));m.put("lastActivity",r.getTimestamp("derniere_activite").toInstant().toString());m.put("otherId",r.getObject("other_id")==null?null:r.getLong("other_id"));m.put("username",r.getString("pseudo"));m.put("displayName",r.getString("nom_affiche"));m.put("phone",r.getString("numero_telephone"));m.put("status",r.getString("statut"));m.put("lastMessage",r.getString("last_message"));m.put("unreadCount",r.getLong("unread_count"));out.add(m);}}}return out;
    }
    public Map<String,Object> createGroup(long owner, String name, List<Long> memberIds) throws SQLException {
        String groupName = name == null ? "" : name.trim();
        if (groupName.isEmpty() || groupName.length() > 80) throw new IllegalArgumentException("Le nom du groupe doit contenir de 1 à 80 caractères.");
        LinkedHashSet<Long> members = new LinkedHashSet<>(memberIds == null ? List.of() : memberIds);
        members.remove(owner);
        if (members.isEmpty()) throw new IllegalArgumentException("Ajoutez au moins un autre membre pour créer un groupe.");
        if (members.size() > 9) throw new IllegalArgumentException("Un groupe peut contenir au maximum 10 personnes, vous compris.");
        if (members.stream().anyMatch(id -> id == null || id <= 0)) throw new IllegalArgumentException("Identifiant de participant invalide.");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                long conversationId;
                try (PreparedStatement p = c.prepareStatement("INSERT INTO chatflow.conversation(nature,group_name) VALUES('GROUPE',?) RETURNING id_conversation")) {
                    p.setString(1, groupName);
                    try (ResultSet r = p.executeQuery()) { r.next(); conversationId = r.getLong(1); }
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO chatflow.participant(id_utilisateur,id_conversation,role) VALUES(?,?,'ADMIN')")) {
                    p.setLong(1, owner); p.setLong(2, conversationId); p.executeUpdate();
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO chatflow.participant(id_utilisateur,id_conversation,role) VALUES(?,?,'MEMBRE')")) {
                    for (long member : members) { p.setLong(1, member); p.setLong(2, conversationId); p.addBatch(); }
                    p.executeBatch();
                }
                c.commit();
                return Map.of("id", conversationId, "conversationId", conversationId, "nature", "GROUPE", "displayName", groupName);
            } catch (Exception error) {
                c.rollback();
                if (error instanceof SQLException sql) throw sql;
                if (error instanceof RuntimeException runtime) throw runtime;
                throw new SQLException(error);
            }
        }
    }

    public Map<String,Object> addGroupMember(long actor, long conversation, long target) throws SQLException {
        if (target <= 0 || actor == target) throw new IllegalArgumentException("Participant invalide.");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement p = c.prepareStatement("SELECT 1 FROM chatflow.conversation c JOIN chatflow.participant p ON p.id_conversation=c.id_conversation WHERE c.id_conversation=? AND c.nature='GROUPE' AND p.id_utilisateur=? AND p.role='ADMIN' AND p.date_sortie IS NULL FOR UPDATE")) {
                    p.setLong(1, conversation); p.setLong(2, actor);
                    try (ResultSet r = p.executeQuery()) { if (!r.next()) throw new IllegalArgumentException("Seul un administrateur du groupe peut ajouter des membres."); }
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO chatflow.participant(id_utilisateur,id_conversation,role) VALUES(?,?,'MEMBRE') ON CONFLICT(id_utilisateur,id_conversation) DO UPDATE SET date_sortie=NULL")) {
                    p.setLong(1, target); p.setLong(2, conversation); p.executeUpdate();
                }
                Map<String,Object> member;
                try (PreparedStatement p = c.prepareStatement("SELECT id_utilisateur,pseudo,nom_affiche,numero_telephone,statut FROM chatflow.utilisateur WHERE id_utilisateur=?")) {
                    p.setLong(1, target);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("Utilisateur introuvable.");
                        member = new LinkedHashMap<>(); member.put("id", r.getLong(1)); member.put("username", r.getString(2));
                        member.put("displayName", r.getString(3)); member.put("phone", r.getString(4)); member.put("status", r.getString(5));
                    }
                }
                c.commit(); return member;
            } catch (Exception error) {
                c.rollback();
                if (error instanceof SQLException sql) throw sql;
                if (error instanceof RuntimeException runtime) throw runtime;
                throw new SQLException(error);
            }
        }
    }

    public Map<String,Object> removeGroupMember(long actor, long conversation, long target) throws SQLException {
        if (actor <= 0 || conversation <= 0 || target <= 0)
            throw new IllegalArgumentException("Identifiant de groupe ou de membre invalide.");
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                // Lock and validate the caller first. This avoids relying on an UPDATE
                // with a self-referencing subquery, which was failing on some PostgreSQL setups.
                String actorSql = "SELECT p.role FROM chatflow.participant p " +
                    "JOIN chatflow.conversation conv ON conv.id_conversation=p.id_conversation " +
                    "WHERE p.id_conversation=? AND p.id_utilisateur=? " +
                    "AND p.date_sortie IS NULL AND conv.nature='GROUPE' FOR UPDATE OF p";
                String actorRole;
                try (PreparedStatement p = c.prepareStatement(actorSql)) {
                    p.setLong(1, conversation);
                    p.setLong(2, actor);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("Vous ne faites plus partie de ce groupe.");
                        actorRole = Objects.toString(r.getString(1), "").trim();
                    }
                }
                if (actor != target && !"ADMIN".equalsIgnoreCase(actorRole))
                    throw new IllegalArgumentException("Seul un administrateur peut supprimer un autre membre.");

                // Do not allow an admin to remove another admin; they must leave themselves.
                String targetSql = "SELECT role FROM chatflow.participant WHERE id_conversation=? " +
                    "AND id_utilisateur=? AND date_sortie IS NULL FOR UPDATE";
                String targetRole;
                try (PreparedStatement p = c.prepareStatement(targetSql)) {
                    p.setLong(1, conversation);
                    p.setLong(2, target);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next()) throw new IllegalArgumentException("Ce membre ne fait déjà plus partie du groupe.");
                        targetRole = Objects.toString(r.getString(1), "").trim();
                    }
                }
                if (actor != target && "ADMIN".equalsIgnoreCase(targetRole))
                    throw new IllegalArgumentException("Vous ne pouvez pas supprimer un autre administrateur.");

                try (PreparedStatement p = c.prepareStatement(
                        "UPDATE chatflow.participant SET date_sortie=CURRENT_TIMESTAMP " +
                        "WHERE id_conversation=? AND id_utilisateur=? AND date_sortie IS NULL")) {
                    p.setLong(1, conversation);
                    p.setLong(2, target);
                    if (p.executeUpdate() != 1)
                        throw new IllegalArgumentException("La suppression du membre n'a pas été effectuée.");
                }
                c.commit();
                return Map.of("conversationId", conversation, "userId", target, "removed", true);
            } catch (Exception e) {
                c.rollback();
                if (e instanceof SQLException sqlError) throw sqlError;
                if (e instanceof RuntimeException runtime) throw runtime;
                throw new SQLException(e);
            }
        }
    }

    public Map<String,Object> renameGroup(long actor, long conversation, String newName) throws SQLException {
        String name = newName == null ? "" : newName.trim();
        if (name.isEmpty() || name.length() > 80) throw new IllegalArgumentException("Le nom doit contenir de 1 à 80 caractères.");
        String sql = "UPDATE chatflow.conversation c SET group_name=? WHERE c.id_conversation=? AND c.nature='GROUPE' " +
            "AND EXISTS (SELECT 1 FROM chatflow.participant p WHERE p.id_conversation=c.id_conversation " +
            "AND p.id_utilisateur=? AND p.role='ADMIN' AND p.date_sortie IS NULL)";
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(sql)) {
            p.setString(1, name); p.setLong(2, conversation); p.setLong(3, actor);
            if (p.executeUpdate() != 1) throw new IllegalArgumentException("Seul un administrateur actif peut modifier le nom du groupe.");
        }
        return Map.of("conversationId", conversation, "displayName", name, "updated", true);
    }

    public List<Map<String,Object>> groupMembers(long actor, long conversation) throws SQLException {
        requireMember(actor, conversation);
        String sql = "SELECT u.id_utilisateur,u.pseudo,u.nom_affiche,u.numero_telephone,u.statut,p.role FROM chatflow.conversation c JOIN chatflow.participant p ON p.id_conversation=c.id_conversation AND p.date_sortie IS NULL JOIN chatflow.utilisateur u ON u.id_utilisateur=p.id_utilisateur WHERE c.id_conversation=? AND c.nature='GROUPE' ORDER BY CASE p.role WHEN 'ADMIN' THEN 0 ELSE 1 END,u.nom_affiche";
        List<Map<String,Object>> out = new ArrayList<>();
        try (Connection c=dataSource.getConnection(); PreparedStatement p=c.prepareStatement(sql)) {
            p.setLong(1, conversation);
            try (ResultSet r=p.executeQuery()) { while (r.next()) {
                Map<String,Object> m = new LinkedHashMap<>(); m.put("id",r.getLong(1)); m.put("username",r.getString(2));
                m.put("displayName",r.getString(3)); m.put("phone",r.getString(4)); m.put("status",r.getString(5)); m.put("role",r.getString(6)); out.add(m);
            }}
        }
        return out;
    }

    /** Adds the finished calls of a private conversation to its messages, oldest first. */
    private void addCallHistory(long conversation,List<Map<String,Object>> out)throws SQLException{
        String sql="""
          SELECT cl.id,cl.caller_id,cl.call_type,cl.status,cl.created_at,cl.answered_at,cl.ended_at,u.pseudo,u.nom_affiche
          FROM chatflow.conversation conv
          JOIN chatflow.participant a ON a.id_conversation=conv.id_conversation
          JOIN chatflow.participant b ON b.id_conversation=conv.id_conversation AND b.id_utilisateur<>a.id_utilisateur
          JOIN chatflow.calls cl ON cl.caller_id=a.id_utilisateur AND cl.receiver_id=b.id_utilisateur
          JOIN chatflow.utilisateur u ON u.id_utilisateur=cl.caller_id
          WHERE conv.id_conversation=? AND conv.nature='PRIVEE' AND cl.status IN ('ENDED','REJECTED','MISSED')
          ORDER BY cl.created_at DESC,cl.id DESC LIMIT 200
          """;
        try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement(sql)){
            p.setLong(1,conversation);
            try(ResultSet r=p.executeQuery()){while(r.next()){
                Timestamp answered=r.getTimestamp("answered_at"),ended=r.getTimestamp("ended_at");
                Map<String,Object> call=new LinkedHashMap<>();
                call.put("callType",r.getString("call_type"));
                call.put("status",r.getString("status"));
                call.put("durationSeconds",answered==null||ended==null?0L:Math.max(0L,(ended.getTime()-answered.getTime())/1000));
                Map<String,Object> m=new LinkedHashMap<>();
                m.put("id",r.getLong("id"));
                m.put("type","APPEL");
                m.put("senderId",r.getLong("caller_id"));
                m.put("sentAt",r.getTimestamp("created_at").toInstant().toString());
                m.put("username",r.getString("pseudo"));
                m.put("displayName",r.getString("nom_affiche"));
                m.put("call",call);
                out.add(m);
            }}
        }
        out.sort(Comparator.comparing(m->java.time.Instant.parse((String)m.get("sentAt"))));
    }
    public List<Map<String,Object>> messages(long me,long conversation,int limit)throws SQLException{
        requireMember(me,conversation);
        try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement("UPDATE chatflow.message_destinataire md SET statut='LU', recu_le=COALESCE(md.recu_le,CURRENT_TIMESTAMP), lu_le=CURRENT_TIMESTAMP FROM chatflow.message m WHERE md.id_message=m.id_message AND md.id_destinataire=? AND m.id_conversation=? AND md.statut<>'LU'")){p.setLong(1,me);p.setLong(2,conversation);p.executeUpdate();}
        String sql="SELECT m.id_message,m.id_expediteur,m.contenu,m.envoye_le,m.modifie_le,u.pseudo,u.nom_affiche,m.type_message,b.id,b.filename,b.content_type,b.byte_size FROM chatflow.message m JOIN chatflow.utilisateur u ON u.id_utilisateur=m.id_expediteur LEFT JOIN chatflow.active_storage_attachments a ON a.record_type='Message' AND a.record_id=m.id_message LEFT JOIN chatflow.active_storage_blobs b ON b.id=a.blob_id WHERE m.id_conversation=? AND m.supprime_le IS NULL ORDER BY m.envoye_le DESC,m.id_message DESC LIMIT ?";
        List<Map<String,Object>> out=new ArrayList<>();try(Connection c=dataSource.getConnection();PreparedStatement p=c.prepareStatement(sql)){p.setLong(1,conversation);p.setInt(2,Math.max(1,Math.min(limit,200)));try(ResultSet r=p.executeQuery()){while(r.next()){Map<String,Object> m=new LinkedHashMap<>();m.put("id",r.getLong(1));m.put("senderId",r.getLong(2));m.put("content",r.getString(3));m.put("sentAt",r.getTimestamp(4).toInstant().toString());m.put("editedAt",r.getTimestamp(5)==null?null:r.getTimestamp(5).toInstant().toString());m.put("username",r.getString(6));m.put("displayName",r.getString(7));m.put("type",r.getString(8));if(r.getObject(9)!=null){Map<String,Object> attachment=new LinkedHashMap<>();attachment.put("id",r.getLong(9));attachment.put("filename",r.getString(10));attachment.put("contentType",r.getString(11));attachment.put("byteSize",r.getLong(12));m.put("attachment",attachment);}out.add(m);}}}Collections.reverse(out);addCallHistory(conversation,out);return out;
    }
    public Map<String,Object> sendMessage(long me,long conversation,String content)throws SQLException{
        String body=content==null?"":content.trim();if(body.isEmpty()||body.length()>4000)throw new IllegalArgumentException("Message must contain 1–4000 characters.");
        try(Connection c=dataSource.getConnection()){c.setAutoCommit(false);try{requireMember(c,me,conversation);long id;String sent;
            try(PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.message(id_conversation,id_expediteur,contenu,type_message) VALUES(?,?,?,'TEXTE') RETURNING id_message,envoye_le")){p.setLong(1,conversation);p.setLong(2,me);p.setString(3,body);try(ResultSet r=p.executeQuery()){r.next();id=r.getLong(1);sent=r.getTimestamp(2).toInstant().toString();}}
            try(PreparedStatement p=c.prepareStatement("INSERT INTO chatflow.message_destinataire(id_message,id_destinataire) SELECT ?,id_utilisateur FROM chatflow.participant WHERE id_conversation=? AND id_utilisateur<>? AND date_sortie IS NULL")){p.setLong(1,id);p.setLong(2,conversation);p.setLong(3,me);p.executeUpdate();}
            try(PreparedStatement p=c.prepareStatement("UPDATE chatflow.conversation SET derniere_activite=CURRENT_TIMESTAMP WHERE id_conversation=?")){p.setLong(1,conversation);p.executeUpdate();}
            c.commit();return Map.of("id",id,"senderId",me,"content",body,"sentAt",sent);
        }catch(Exception e){c.rollback();if(e instanceof SQLException s)throw s;if(e instanceof RuntimeException re)throw re;throw new SQLException(e);}}}
    /** Returns only active conversation members, excluding the authenticated sender. */
    public List<Long> activeParticipantIds(long me, long conversation) throws SQLException {
        requireMember(me, conversation);
        String sql = "SELECT id_utilisateur FROM chatflow.participant WHERE id_conversation=? AND date_sortie IS NULL AND id_utilisateur<>? ORDER BY id_utilisateur";
        List<Long> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement p = c.prepareStatement(sql)) {
            p.setLong(1, conversation);
            p.setLong(2, me);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) ids.add(r.getLong(1));
            }
        }
        return ids;
    }

    private void requireMember(long me,long conv)throws SQLException{try(Connection c=dataSource.getConnection()){requireMember(c,me,conv);}}
    private void requireMember(Connection c,long me,long conv)throws SQLException{try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM chatflow.participant WHERE id_utilisateur=? AND id_conversation=? AND date_sortie IS NULL")){p.setLong(1,me);p.setLong(2,conv);try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("You are not a member of this conversation.");}}}
    private boolean friendshipExists(Connection c,long a,long b)throws SQLException{try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM chatflow.friendship WHERE user_low=LEAST(?,?) AND user_high=GREATEST(?,?)")){p.setLong(1,a);p.setLong(2,b);p.setLong(3,a);p.setLong(4,b);try(ResultSet r=p.executeQuery()){return r.next();}}}
    private Map<String,Object> user(ResultSet r)throws SQLException{Map<String,Object> m=new LinkedHashMap<>();m.put("id",r.getLong("id_utilisateur"));m.put("username",r.getString("pseudo"));m.put("displayName",r.getString("nom_affiche"));m.put("phone",r.getString("numero_telephone"));m.put("status",r.getString("statut"));return m;}
}
