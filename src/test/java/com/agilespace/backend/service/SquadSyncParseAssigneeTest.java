package com.agilespace.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** parseIssue: qual identificação do responsável vai para a issue (a mesma do roster e das horas). */
class SquadSyncParseAssigneeTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SquadSyncService sync = new SquadSyncService(null, null, null, null, mapper, mock(JiraDateFieldResolver.class));

    private JsonNode issue(String assigneeJson) throws Exception {
        return mapper.readTree("{\"key\":\"A-1\",\"fields\":{\"summary\":\"x\",\"created\":\"2026-10-01T10:00:00.000-0300\","
                + "\"updated\":\"2026-10-05T10:00:00.000-0300\",\"assignee\":" + assigneeJson + "}}");
    }

    @Test
    @DisplayName("Jira Server: grava o nome de usuário, não a chave interna JIRAUSER")
    void server() throws Exception {
        var p = sync.parseIssue(issue("{\"name\":\"wanderson.alves\",\"key\":\"JIRAUSER98908\",\"displayName\":\"Wanderson Alves Santos\"}"), null);
        assertEquals("wanderson.alves", p.assigneeId());
        assertEquals("Wanderson Alves Santos", p.assigneeName());
    }

    @Test
    @DisplayName("Jira Cloud: grava o accountId")
    void cloud() throws Exception {
        assertEquals("5f1a", sync.parseIssue(issue("{\"accountId\":\"5f1a\",\"displayName\":\"Ana\"}"), null).assigneeId());
    }

    @Test
    @DisplayName("Sem nome de usuário, fica a chave interna")
    void soChave() throws Exception {
        assertEquals("JIRAUSER1", sync.parseIssue(issue("{\"key\":\"JIRAUSER1\",\"displayName\":\"Zé\"}"), null).assigneeId());
    }
}
