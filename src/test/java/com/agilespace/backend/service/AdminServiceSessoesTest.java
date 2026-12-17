package com.agilespace.backend.service;

import com.agilespace.backend.dto.UnifiedSessionDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Admin › Histórico de sessões")
class AdminServiceSessoesTest {

    static UnifiedSessionDto s(String id, String type, String createdAt) {
        return UnifiedSessionDto.builder().id(id).type(type).createdAt(createdAt).participantCount(0).build();
    }

    @Test
    @DisplayName("Uma tabela com erro não esvazia a lista: os outros tipos continuam, mais novos primeiro")
    @SuppressWarnings("unchecked")
    void umaFalhaNaoApagaTudo() {
        AdminService service = new AdminService();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ReflectionTestUtils.setField(service, "jdbcTemplate", jdbc);
        when(jdbc.query(contains("FROM poker_rooms"), any(RowMapper.class))).thenReturn(List.of(s("p1", "poker", "2026-12-10T09:00:00Z")));
        when(jdbc.query(contains("FROM retro_boards"), any(RowMapper.class))).thenReturn(List.of(s("r1", "retro", "2026-12-12 10:00:00.0")));
        when(jdbc.query(contains("FROM sprint_plannings"), any(RowMapper.class))).thenThrow(new RuntimeException("coluna nao existe"));
        when(jdbc.query(contains("FROM health_check_boards"), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.query(contains("FROM brainstorming_boards"), any(RowMapper.class))).thenReturn(List.of(s("b1", "brainstorm", null)));

        List<UnifiedSessionDto> out = service.getSessions();

        assertEquals(List.of("r1", "p1", "b1"), out.stream().map(UnifiedSessionDto::getId).toList());
    }

    @Test
    @DisplayName("Sprint Planning conta as pessoas na tabela nova (a coluna members saiu na V19)")
    void planningSemColunaMembers() {
        String sql = AdminService.SESSION_QUERIES.get("sprint_planning");
        assertTrue(sql.contains("sprint_planning_members"));
        assertFalse(sql.contains("jsonb_typeof(members)"));
        assertEquals(List.of("poker", "retro", "health", "brainstorm", "showcase", "sprint_planning"), List.copyOf(AdminService.SESSION_QUERIES.keySet()));
    }

    @Test
    @DisplayName("Participações: cada origem soma sozinha (uma tabela com erro não zera o total) e usa as tabelas atuais")
    @SuppressWarnings("unchecked")
    void participacoesPorOrigem() {
        assertTrue(AdminService.PARTICIPATION_QUERIES.stream().anyMatch(q -> q.contains("sprint_planning_members")));
        assertTrue(AdminService.PARTICIPATION_QUERIES.stream().anyMatch(q -> q.contains("showcase_members")));
        assertTrue(AdminService.PARTICIPATION_QUERIES.stream().noneMatch(q -> q.contains("jsonb_typeof(members)")));

        AdminService service = new AdminService();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ReflectionTestUtils.setField(service, "jdbcTemplate", jdbc);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(4L);
        when(jdbc.queryForObject(contains("FROM showcase_members"), eq(Long.class))).thenThrow(new RuntimeException("tabela nao existe"));

        long total = ReflectionTestUtils.invokeMethod(service, "countTotalParticipations");

        assertEquals(16L, total, "4 origens de 4 + a que falhou fora");
    }
}
