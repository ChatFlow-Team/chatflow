package com.chaflow.server.dao;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.*;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GroupConversationTest {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("chatflow_groups_test").withUsername("chatflow_test").withPassword("test-only");
    private static PGSimpleDataSource dataSource;
    private ChatDAO chat;
    private GroupCallDAO calls;

    @BeforeAll static void start() {
        POSTGRES.start();
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl()); dataSource.setUser(POSTGRES.getUsername()); dataSource.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).schemas("chatflow").defaultSchema("chatflow")
                .locations("classpath:db/migration").load().migrate();
    }
    @AfterAll static void stop() { POSTGRES.stop(); }

    @BeforeEach void fixtures() throws SQLException {
        chat = new ChatDAO(dataSource);
        calls = new GroupCallDAO(dataSource);
        try (Connection c=dataSource.getConnection(); Statement s=c.createStatement()) {
            s.execute("TRUNCATE chatflow.utilisateur RESTART IDENTITY CASCADE");
            s.execute("INSERT INTO chatflow.utilisateur(numero_telephone,mot_de_passe,pseudo,nom_affiche) VALUES " +
                    "('+212600000001','fake','one','One'),('+212600000002','fake','two','Two'),('+212600000003','fake','three','Three')");
        }
    }

    @Test void createsNamedGroupsAndAllowsAdminsToAddRegisteredMembers() throws Exception {
        Map<String,Object> created=chat.createGroup(1,"Projet PFA",List.of(2L));
        long id=((Number)created.get("conversationId")).longValue();
        assertEquals("GROUPE",created.get("nature"));
        assertEquals("Projet PFA",chat.conversations(1).stream().filter(c -> ((Number)c.get("id")).longValue()==id).findFirst().orElseThrow().get("displayName"));
        assertEquals(2,chat.groupMembers(1,id).size());
        chat.addGroupMember(1,id,3);
        assertEquals(3,chat.groupMembers(1,id).size());
        assertThrows(IllegalArgumentException.class, () -> chat.addGroupMember(2,id,1));
    }

    @Test void newlyAddedMemberCanBeInvitedIntoAnAlreadyRunningGroupCall() throws Exception {
        long id=((Number)chat.createGroup(1,"Equipe",List.of(2L)).get("conversationId")).longValue();
        Map<String,Object> started=calls.start(1,id,"VIDEO");
        long callId=((Number)started.get("callId")).longValue();
        calls.join(2,callId);
        chat.addGroupMember(1,id,3);
        Map<String,Object> invitation=calls.inviteNewMember(1,id,3);
        assertNotNull(invitation);
        assertEquals(callId,((Number)invitation.get("callId")).longValue());
        assertEquals("INVITED",invitation.get("participantStatus"));
        assertEquals("VIDEO",invitation.get("type"));
    }

    @Test void groupCallEndsAutomaticallyWhenLastJoinedParticipantLeaves() throws Exception {
        long conversationId=((Number)chat.createGroup(1,"Equipe",List.of(2L)).get("conversationId")).longValue();
        long callId=((Number)calls.start(1,conversationId,"AUDIO").get("callId")).longValue();
        calls.join(2,callId);

        Map<String,Object> firstLeave=calls.leave(1,callId);
        assertEquals("ACTIVE",firstLeave.get("status"));
        assertEquals(1,firstLeave.get("participantCount"));

        Map<String,Object> lastLeave=calls.leave(2,callId);
        assertEquals("ENDED",lastLeave.get("status"));
        assertEquals(0,lastLeave.get("participantCount"));
    }
}
