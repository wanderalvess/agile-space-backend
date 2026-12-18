package com.agilespace.backend.service;

import com.agilespace.backend.domain.PersonalAlert;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadWorklogSync;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("PersonalAlertService - avisos pessoais")
class PersonalAlertServiceTest {

    static final ZoneId Z = ZoneId.of("America/Sao_Paulo");
    // 2026-12-17 é quinta; 2026-12-18 é sexta.
    static final LocalDate QUINTA = LocalDate.of(2026, 12, 17);
    static final LocalDate SEXTA = LocalDate.of(2026, 12, 18);

    static SquadIssueSnapshot item(String chave, String cat, Integer parado) {
        SquadIssueSnapshot i = new SquadIssueSnapshot();
        i.setJiraKey(chave);
        i.setStatusCategory(cat);
        i.setStaleSinceDays(parado);
        return i;
    }

    static SquadWorklogSync sync(String status, LocalDateTime em, LocalDate de, LocalDate ate) {
        return SquadWorklogSync.builder().squadId("S").status(status).syncedAt(em).windowFrom(de).windowTo(ate).build();
    }

    @Test
    @DisplayName("padrões: nascem desligados, 09:30; resumo na sexta às 16:00; parados com limite 3")
    void padroes() {
        var h = PersonalAlertService.padrao("u", PersonalAlertService.LEMBRETE_HORAS);
        assertFalse(h.isAtivo());
        assertEquals("09:30", h.getHora());
        var r = PersonalAlertService.padrao("u", PersonalAlertService.RESUMO_SEMANAL);
        assertEquals("16:00", r.getHora());
        assertEquals(5, r.getDiaSemana());
        assertEquals(3, PersonalAlertService.padrao("u", PersonalAlertService.MEUS_PARADOS).getLimiteDias());
    }

    @Test
    @DisplayName("lembrete de horas só fala quando as horas do dia são zero")
    void textoHoras() {
        assertTrue(PersonalAlertService.textoHoras(LocalDate.of(2026, 12, 16), 0).orElseThrow().corpo().contains("16/12"));
        assertTrue(PersonalAlertService.textoHoras(LocalDate.of(2026, 12, 16), 0.5).isEmpty());
    }

    @Test
    @DisplayName("a leitura das horas só vale se foi depois do fim do dia, boa e cobrindo o dia")
    void leituraRecente() {
        LocalDate dia = LocalDate.of(2026, 12, 16);
        LocalDate de = dia.minusDays(5), ate = dia;
        assertTrue(PersonalAlertService.leituraRecente(sync("OK", dia.plusDays(1).atTime(7, 0), de, ate), dia));
        assertFalse(PersonalAlertService.leituraRecente(sync("OK", dia.atTime(15, 0), de, ate), dia), "lida antes de o dia acabar");
        assertFalse(PersonalAlertService.leituraRecente(sync("ERROR", dia.plusDays(1).atTime(7, 0), de, ate), dia));
        assertFalse(PersonalAlertService.leituraRecente(sync("OK", dia.plusDays(1).atTime(7, 0), de, dia.minusDays(1)), dia), "janela não cobre o dia");
        assertFalse(PersonalAlertService.leituraRecente(null, dia));
    }

    @Test
    @DisplayName("itens parados: respeita o limite, ignora concluídos e resume com até 3 chaves")
    void textoParados() {
        var itens = List.of(item("K-1", "indeterminate", 5), item("K-2", "new", 3), item("K-3", "done", 9), item("K-4", "new", 2),
                item("K-5", "indeterminate", 4), item("K-6", "new", 7));
        var t = PersonalAlertService.textoParados(itens, 3).orElseThrow();
        assertTrue(t.corpo().startsWith("4 itens seus estão parados há 3 dias ou mais (o mais antigo, há 7 dias)"), t.corpo());
        var umDia = PersonalAlertService.textoParados(List.of(item("K-9", "new", 1)), 1).orElseThrow();
        assertTrue(umDia.corpo().startsWith("1 item seu está parado há 1 dia ou mais (o mais antigo, há 1 dia)"), umDia.corpo());
        assertTrue(t.corpo().contains("K-1, K-2, K-5 e mais 1"), t.corpo());
        assertTrue(PersonalAlertService.textoParados(itens, 10).isEmpty());
        assertTrue(PersonalAlertService.textoParados(List.of(item("K-1", "indeterminate", null)), 1).isEmpty());
    }

    @Test
    @DisplayName("resumo semanal: contagens, horas da semana, o que resta e os dias úteis; sem itens não envia")
    void textoResumo() {
        var t = PersonalAlertService.textoResumo("Sprint 14", 5, 3, 2, 22.5, 18.0, 4).orElseThrow();
        assertEquals("Sprint 14: 5 itens seus concluídos, 3 em andamento e 2 a fazer. Horas lançadas nesta semana: 22,5 h. Restam 18 h estimadas nos itens abertos. Faltam 4 dias úteis para o fim da sprint.", t.corpo());
        var um = PersonalAlertService.textoResumo(null, 1, 0, 0, null, 0, 1).orElseThrow();
        assertEquals("Sprint atual: 1 item seu concluído, 0 em andamento e 0 a fazer. Falta 1 dia útil para o fim da sprint.", um.corpo());
        assertTrue(PersonalAlertService.textoResumo("S", 0, 0, 0, 3.0, 0, 3).isEmpty());
    }

    @Test
    @DisplayName("devido: ligado, dia agendado, passou do horário e ainda não processado hoje")
    void devido() {
        var p = PersonalAlertService.padrao("u", PersonalAlertService.LEMBRETE_HORAS);
        p.setAtivo(true);
        assertFalse(PersonalAlertService.isDevido(p, ZonedDateTime.of(QUINTA, java.time.LocalTime.of(9, 0), Z)));
        assertTrue(PersonalAlertService.isDevido(p, ZonedDateTime.of(QUINTA, java.time.LocalTime.of(9, 30), Z)));
        p.setUltimoDiaProcessado(QUINTA);
        assertFalse(PersonalAlertService.isDevido(p, ZonedDateTime.of(QUINTA, java.time.LocalTime.of(10, 0), Z)));
        assertFalse(PersonalAlertService.isDevido(p, ZonedDateTime.of(LocalDate.of(2026, 12, 19), java.time.LocalTime.of(10, 0), Z)), "sábado");
        p.setAtivo(false);
        assertFalse(PersonalAlertService.isDevido(p, ZonedDateTime.of(SEXTA, java.time.LocalTime.of(10, 0), Z)));
    }

    @Test
    @DisplayName("resumo semanal só vence no dia escolhido")
    void resumoNoDia() {
        var p = PersonalAlertService.padrao("u", PersonalAlertService.RESUMO_SEMANAL);
        p.setAtivo(true);
        assertFalse(PersonalAlertService.isDevido(p, ZonedDateTime.of(QUINTA, java.time.LocalTime.of(17, 0), Z)));
        assertTrue(PersonalAlertService.isDevido(p, ZonedDateTime.of(SEXTA, java.time.LocalTime.of(16, 0), Z)));
    }

    @Test
    @DisplayName("próximo envio cai no próximo dia agendado depois de agora")
    void proximoEnvio() {
        var p = PersonalAlertService.padrao("u", PersonalAlertService.RESUMO_SEMANAL);
        p.setAtivo(true);
        String prox = PersonalAlertService.proximoEnvio(p, ZonedDateTime.of(SEXTA, java.time.LocalTime.of(17, 0), Z));
        assertNotNull(prox);
        assertTrue(prox.startsWith("2026-12-25"), prox);   // próxima sexta, 16:00 -03:00 = 19:00Z
        var h = PersonalAlertService.padrao("u", PersonalAlertService.LEMBRETE_HORAS);
        assertTrue(PersonalAlertService.proximoEnvio(h, ZonedDateTime.of(SEXTA, java.time.LocalTime.of(10, 0), Z)).startsWith("2026-12-21"));
    }
}
