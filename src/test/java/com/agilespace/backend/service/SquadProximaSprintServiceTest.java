package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.service.SquadProximaSprintService.Entrada;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("SquadProximaSprintService - horas por papel na próxima sprint")
class SquadProximaSprintServiceTest {

    static final SquadProximaSprintService.Sprint SPRINT = new SquadProximaSprintService.Sprint("77", "Sprint 15", "2026-12-21", "2026-01-01", null);

    static SquadMember membro(String conta, String nome, String papel) {
        return SquadMember.builder().jiraAccountId(conta).displayName(nome).role(papel).build();
    }

    static Entrada item(String chave, String conta, String nome, Long horas) {
        return new Entrada(chave, "Tarefa " + chave, "Sub-task", "To Do", false, conta, nome, horas == null ? null : horas * 3600);
    }

    @Test
    @DisplayName("soma por papel e por pessoa e ordena do papel com mais horas")
    void somaPorPapel() {
        var roster = List.of(membro("a", "Ana", "Developer"), membro("b", "Bruno", "Developer"), membro("c", "Carla", "QA"));
        var entradas = List.of(item("K-1", "a", "Ana", 10L), item("K-2", "b", "Bruno", 6L), item("K-3", "a", "Ana", 4L), item("K-4", "c", "Carla", 8L));
        var r = SquadProximaSprintService.calcular(SPRINT, entradas, roster, SquadProximaSprintService.Capacidade.vazia(), false);
        assertEquals(28.0, r.horasTotais());
        assertEquals(2, r.papeis().size());
        assertEquals("Developer", r.papeis().get(0).papel());
        assertEquals(20.0, r.papeis().get(0).horas());
        assertEquals(2, r.papeis().get(0).pessoas());
        assertEquals("Ana", r.papeis().get(0).detalhe().get(0).nome());
        assertEquals(14.0, r.papeis().get(0).detalhe().get(0).horas());
        assertEquals("QA", r.papeis().get(1).papel());
    }

    @Test
    @DisplayName("issue sem estimativa é contada à parte e não vira zero escondido")
    void semEstimativa() {
        var roster = List.of(membro("a", "Ana", "Developer"));
        var r = SquadProximaSprintService.calcular(SPRINT, List.of(item("K-1", "a", "Ana", 5L), item("K-2", "a", "Ana", null)), roster, SquadProximaSprintService.Capacidade.vazia(), false);
        assertEquals(5.0, r.horasTotais());
        assertEquals(1, r.itensSemEstimativa());
        assertEquals(1, r.papeis().get(0).semEstimativa());
        assertEquals(2, r.itensTotais());
    }

    @Test
    @DisplayName("sem responsável e pessoa fora do time ficam em grupos próprios, no fim")
    void gruposEspeciais() {
        var roster = List.of(membro("a", "Ana", "QA"));
        var entradas = List.of(item("K-1", null, "", 40L), item("K-2", "x", "Visitante", 3L), item("K-3", "a", "Ana", 2L));
        var r = SquadProximaSprintService.calcular(SPRINT, entradas, roster, SquadProximaSprintService.Capacidade.vazia(), false);
        assertEquals(1, r.itensSemResponsavel());
        assertEquals("QA", r.papeis().get(0).papel());
        var ultimos = r.papeis().subList(1, 3).stream().map(p -> p.papel()).toList();
        assertTrue(ultimos.contains("Sem responsável") && ultimos.contains("Fora do time"), ultimos.toString());
        var semResp = r.papeis().stream().filter(p -> p.papel().equals("Sem responsável")).findFirst().orElseThrow();
        assertEquals(0, semResp.pessoas());
        assertEquals(40.0, semResp.horas());
    }

    @Test
    @DisplayName("a conta do Jira casa sem diferenciar maiúsculas")
    void contaSemCaixa() {
        var roster = List.of(membro("AbC123", "Ana", "Developer"));
        var r = SquadProximaSprintService.calcular(SPRINT, List.of(item("K-1", "abc123", "x", 2L)), roster, SquadProximaSprintService.Capacidade.vazia(), false);
        assertEquals("Developer", r.papeis().get(0).papel());
        assertEquals("Ana", r.itens().get(0).responsavel());
    }

    @Test
    @DisplayName("sprint sem issues devolve zeros e lista vazia, não erro")
    void vazia() {
        var r = SquadProximaSprintService.calcular(SPRINT, List.of(), List.of(), SquadProximaSprintService.Capacidade.vazia(), false);
        assertEquals(0.0, r.horasTotais());
        assertTrue(r.papeis().isEmpty());
        assertTrue(r.encontrada());
    }

    static final java.util.List<java.time.LocalDate> DIAS = java.util.stream.Stream.iterate(java.time.LocalDate.of(2026, 12, 21), d -> d.plusDays(1))
            .limit(14).filter(com.agilespace.backend.service.SquadHoursService::isBusinessDay).toList();

    @Test
    @DisplayName("capacidade = horas por dia x dias úteis sem ausência, com padrão da squad quando a pessoa não tem")
    void capacidadePorPessoa() {
        var ana = membro("a", "Ana", "Developer");
        ana.setCapacityHoursPerDay(5.0);
        var bruno = membro("b", "Bruno", "Developer");
        var cal = new SquadCalendarService.Calendar(java.util.Map.of(), java.util.Map.of("b", java.util.Map.of(DIAS.get(0), "férias", DIAS.get(1), "férias")));
        var cap = SquadProximaSprintService.capacidade(List.of(ana, bruno), DIAS, cal, 6.0);
        assertEquals(10, cap.diasUteis());
        assertEquals(50.0, cap.porConta().get("a"));
        assertEquals(48.0, cap.porConta().get("b"));
    }

    @Test
    @DisplayName("carga compara horas alocadas com a capacidade, por pessoa, por papel e no total; quem não recebeu issue aparece")
    void cargaContraCapacidade() {
        var ana = membro("a", "Ana", "Developer");
        var bruno = membro("b", "Bruno", "Developer");
        var carla = membro("c", "Carla", "QA");
        var cap = SquadProximaSprintService.capacidade(List.of(ana, bruno, carla), DIAS, SquadCalendarService.Calendar.empty(), 6.0);   // 60 h cada
        var entradas = List.of(item("K-1", "a", "Ana", 72L), item("K-2", "b", "Bruno", 30L), item("K-3", "a", "Ana", 4L));
        var r = SquadProximaSprintService.calcular(SPRINT, entradas, List.of(ana, bruno, carla), cap, false);
        assertEquals(180.0, r.capacidadeH());
        assertEquals(106.0, r.horasTotais());
        assertEquals(58.9, r.cargaPct());
        var dev = r.papeis().stream().filter(p -> p.papel().equals("Developer")).findFirst().orElseThrow();
        assertEquals(120.0, dev.capacidadeH());
        assertEquals(88.3, dev.cargaPct());
        var anaP = dev.detalhe().stream().filter(p -> p.nome().equals("Ana")).findFirst().orElseThrow();
        assertEquals(126.7, anaP.cargaPct());
        assertEquals("sobrecarga", anaP.sinal());
        var qa = r.papeis().stream().filter(p -> p.papel().equals("QA")).findFirst().orElseThrow();
        assertEquals(0.0, qa.horas());
        assertEquals("folga", qa.detalhe().get(0).sinal());
        assertEquals("acima da capacidade", SquadProximaSprintService.sinal(110));
        assertEquals(null, SquadProximaSprintService.sinal(80));
    }

    @Test
    @DisplayName("datas da sprint ausentes ou inválidas não geram capacidade")
    void datasInvalidas() {
        assertEquals(null, SquadProximaSprintService.dia(null));
        assertEquals(null, SquadProximaSprintService.dia("amanhã"));
        assertEquals(java.time.LocalDate.of(2026, 12, 21), SquadProximaSprintService.dia("2026-12-21T00:00:00.000Z"));
    }

    @Test
    @DisplayName("dias preenchidos pela liderança viram capacidade = (dias) x horas por dia e marcam a origem")
    void capacidadeInformada() {
        var ana = membro("a", "Ana", "Developer");
        var bruno = membro("b", "Bruno", "Developer");
        var cfgAna = new SquadCapacityService.ResolvedPersonConfig("a", "DEV", 7, 2, 5.5, false, false, false, false, null, null, null, null);
        var cfgBruno = new SquadCapacityService.ResolvedPersonConfig("b", "DEV", 8, 0, 6.0, false, true, false, false, null, null, null, null);
        var cfgSem = java.util.Map.of("a", cfgAna, "b", cfgBruno);
        var cap = SquadProximaSprintService.capacidade(List.of(ana, bruno), DIAS, SquadCalendarService.Calendar.empty(), 6.0, cfgSem);
        assertEquals(49.5, cap.porConta().get("a"));
        assertEquals("informada", cap.detalhes().get("a").origem());
        assertEquals(48.0, cap.porConta().get("b"));
        assertEquals("herdada", cap.detalhes().get("b").origem());
        var r = SquadProximaSprintService.calcular(SPRINT, List.of(item("K-1", "a", "Ana", 50L)), List.of(ana, bruno), cap, false);
        var anaP = r.papeis().get(0).detalhe().stream().filter(p -> p.nome().equals("Ana")).findFirst().orElseThrow();
        assertEquals(101.0, anaP.cargaPct());
        assertEquals(7, anaP.cap().diasCodTeste());
        assertEquals("informada", anaP.cap().origem());
    }

    @Test
    @DisplayName("dias zerados voltam para a conta pelo calendário e dizem que foi calculada")
    void diasZeradosCalculam() {
        var ana = membro("a", "Ana", "Developer");
        var cfg = new SquadCapacityService.ResolvedPersonConfig("a", "DEV", 0, 0, 8.0, false, false, false, false, null, null, null, null);
        var cap = SquadProximaSprintService.capacidade(List.of(ana), DIAS, SquadCalendarService.Calendar.empty(), 6.0, java.util.Map.of("a", cfg));
        assertEquals(60.0, cap.porConta().get("a"));
        assertEquals("calculada", cap.detalhes().get("a").origem());
    }

    @Test
    @DisplayName("duas pessoas com o mesmo nome continuam em linhas separadas")
    void homonimos() {
        var um = membro("a", "Ana Lima", "Developer");
        var outra = membro("b", "Ana Lima", "Developer");
        var cap = SquadProximaSprintService.capacidade(List.of(um, outra), DIAS, SquadCalendarService.Calendar.empty(), 6.0);
        var r = SquadProximaSprintService.calcular(SPRINT, List.of(item("K-1", "a", "Ana Lima", 30L), item("K-2", "b", "Ana Lima", 12L)), List.of(um, outra), cap, false);
        var dev = r.papeis().get(0);
        assertEquals(2, dev.pessoas());
        assertEquals(120.0, dev.capacidadeH());
        assertEquals(List.of(30.0, 12.0), dev.detalhe().stream().map(p -> p.horas()).toList());
        assertEquals("a", dev.detalhe().get(0).cap().contaId());
    }
}
