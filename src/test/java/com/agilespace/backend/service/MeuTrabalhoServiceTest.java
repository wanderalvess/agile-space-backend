package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoNota;
import com.agilespace.backend.repository.MeuTrabalhoNotaRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("MeuTrabalhoService - meu trabalho no Jira")
class MeuTrabalhoServiceTest {

    static final ObjectMapper M = new ObjectMapper();
    static final Set<String> EU = Set.of("acc-eu");

    static JsonNode wl(String conta, String started, long seg) throws Exception {
        return M.readTree("{\"author\":{\"accountId\":\"" + conta + "\"},\"started\":\"" + started + "\",\"timeSpentSeconds\":" + seg + "}");
    }

    @Test
    @DisplayName("soma só as horas da própria pessoa dentro do período e guarda o último dia")
    void somaSoMinhas() throws Exception {
        Map<String, MeuTrabalhoService.Trabalho> acc = new LinkedHashMap<>();
        MeuTrabalhoService.acumular(acc, "VD-1", "Titulo", "Bug", List.of(
                wl("acc-eu", "2026-12-10T10:00:00.000-0300", 3600),
                wl("acc-eu", "2026-12-15T10:00:00.000-0300", 5400),
                wl("ACC-OUTRO", "2026-12-16T10:00:00.000-0300", 7200),
                wl("acc-eu", "2026-11-01T10:00:00.000-0300", 3600)),
                EU, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 17));
        var t = acc.get("VD-1");
        assertEquals(5400 + 3600, t.segundos());
        assertEquals(LocalDate.of(2026, 12, 15), t.ultimoDia());
    }

    @Test
    @DisplayName("issue em que só colegas lançaram não entra")
    void soColegas() throws Exception {
        Map<String, MeuTrabalhoService.Trabalho> acc = new LinkedHashMap<>();
        MeuTrabalhoService.acumular(acc, "VD-2", "T", "Tarefa", List.of(wl("acc-outro", "2026-12-10T10:00:00.000-0300", 3600)),
                EU, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 17));
        assertTrue(acc.isEmpty());
    }

    @Test
    @DisplayName("reconhece a pessoa pelo usuário ou chave do Jira Server, sem diferenciar maiúsculas")
    void reconheceVariantes() throws Exception {
        assertTrue(MeuTrabalhoService.ehMeu(M.readTree("{\"name\":\"ACC-Eu\"}"), EU));
        assertTrue(MeuTrabalhoService.ehMeu(M.readTree("{\"key\":\"acc-eu\"}"), EU));
        assertFalse(MeuTrabalhoService.ehMeu(M.readTree("{\"displayName\":\"acc-eu\"}"), EU), "nunca por nome de exibição");
    }

    @Test
    @DisplayName("monta o resultado: mais recente primeiro, horas com 1 casa, anotações e tipo vazio")
    void montar() {
        var a = new MeuTrabalhoService.Trabalho("VD-1", "A", "Bug", 5400, LocalDate.of(2026, 12, 10));
        var b = new MeuTrabalhoService.Trabalho("VD-2", "B", "", 3600, LocalDate.of(2026, 12, 15));
        var nota = MeuTrabalhoNota.builder().userId("u").issueKey("VD-1").stack("Java").observacao("ajuste").build();
        var r = MeuTrabalhoService.montar(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 17), List.of(a, b), Map.of("VD-1", nota), false, "https://jira.exemplo.com");
        assertEquals(2.5, r.horasTotais());
        assertEquals("https://jira.exemplo.com", r.jiraUrl());
        assertEquals("VD-2", r.itens().get(0).chave());
        assertEquals("Sem tipo", r.itens().get(0).tipo());
        assertEquals("", r.itens().get(0).stack());
        assertEquals(1.5, r.itens().get(1).horas());
        assertEquals("Java", r.itens().get(1).stack());
        assertEquals("ajuste", r.itens().get(1).observacao());
    }

    @Test
    @DisplayName("subtarefa sem anotação mostra a da principal, campo a campo, e diz de onde veio; a dela vale primeiro")
    void herdaDaPrincipal() {
        LocalDate d = LocalDate.of(2026, 12, 10);
        var semNada = new MeuTrabalhoService.Trabalho("VD-11", "Codificação", "Codificação (Sub-tarefa)", 3600, d).comPrincipal("VD-10", "Venda com lote");
        var comStack = new MeuTrabalhoService.Trabalho("VD-12", "Defeito", "Defeito (Sub-tarefa)", 3600, d).comPrincipal("VD-10", "Venda com lote");
        var semPai = new MeuTrabalhoService.Trabalho("VD-20", "Gestão", "Gestão", 3600, d).comPrincipal("", "");
        var pai = MeuTrabalhoNota.builder().userId("u").issueKey("VD-10").stack("Banco").observacao("lote vazio na venda").build();
        var dela = MeuTrabalhoNota.builder().userId("u").issueKey("VD-12").stack("Java").build();
        var r = MeuTrabalhoService.montar(d, d, List.of(semNada, comStack, semPai), Map.of("VD-10", pai, "VD-12", dela), false, "");
        var i11 = r.itens().stream().filter(i -> i.chave().equals("VD-11")).findFirst().orElseThrow();
        assertEquals("Banco", i11.stack());
        assertEquals("lote vazio na venda", i11.observacao());
        assertEquals("VD-10", i11.principal());
        assertEquals("Venda com lote", i11.principalTitulo());
        assertEquals("VD-10", i11.herdadaDe());
        var i12 = r.itens().stream().filter(i -> i.chave().equals("VD-12")).findFirst().orElseThrow();
        assertEquals("Java", i12.stack(), "a stack da própria subtarefa vale");
        assertEquals("lote vazio na venda", i12.observacao(), "a observação que falta vem da principal");
        assertEquals("VD-10", i12.herdadaDe());
        var i20 = r.itens().stream().filter(i -> i.chave().equals("VD-20")).findFirst().orElseThrow();
        assertNull(i20.principal());
        assertNull(i20.herdadaDe());
    }

    @Test
    @DisplayName("o endereço do Jira ganha https e só aceita http(s)")
    void urlBase() {
        assertEquals("https://empresa.atlassian.net", MeuTrabalhoService.urlBase("empresa.atlassian.net"));
        assertEquals("http://jira.local:8080", MeuTrabalhoService.urlBase("http://jira.local:8080/"));
        assertEquals("", MeuTrabalhoService.urlBase("javascript:alert(1)"));
        assertEquals("", MeuTrabalhoService.urlBase(null));
    }

    MeuTrabalhoService servico(MeuTrabalhoNotaRepository repo) {
        return new MeuTrabalhoService(null, null, null, null, repo, null, M);
    }

    @Test
    @DisplayName("salvar a anotação valida chave, stack e tamanho; guarda e normaliza")
    void salvarNota() {
        var repo = mock(MeuTrabalhoNotaRepository.class);
        when(repo.findByUserIdAndIssueKey("u", "VD-9")).thenReturn(Optional.empty());
        when(repo.save(any(MeuTrabalhoNota.class))).thenAnswer(i -> i.getArgument(0));
        var s = servico(repo);
        var n = s.salvarNota("u", "vd-9", new MeuTrabalhoService.NotaRequest("Java", "  ajuste  "));
        assertEquals("VD-9", n.chave());
        assertEquals("Java", n.stack());
        assertEquals("ajuste", n.observacao());
        assertEquals("", s.salvarNota("u", "VD-9", new MeuTrabalhoService.NotaRequest("", null)).stack());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> s.salvarNota("u", "VD-9", new MeuTrabalhoService.NotaRequest("Cobol", ""))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> s.salvarNota("u", "../x", new MeuTrabalhoService.NotaRequest("", ""))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> s.salvarNota("u", "VD-9", new MeuTrabalhoService.NotaRequest("", "x".repeat(501)))).getStatusCode().value());
    }

    @Test
    @DisplayName("período inválido ou maior que um ano é recusado antes de consultar o Jira")
    void periodo() {
        var s = servico(mock(MeuTrabalhoNotaRepository.class));
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> s.listar("u", LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 1))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> s.listar("u", LocalDate.of(2025, 1, 1), LocalDate.of(2026, 12, 17))).getStatusCode().value());
    }
}
