package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoManual;
import com.agilespace.backend.repository.MeuTrabalhoManualRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("MeuTrabalhoService - trabalho fora do Jira (MEU-n)")
class MeuTrabalhoManualTest {

    final MeuTrabalhoManualRepository repo = mock(MeuTrabalhoManualRepository.class);
    final MeuTrabalhoService service = new MeuTrabalhoService(null, null, null, null, null, repo, new ObjectMapper());

    @Test
    @DisplayName("cria com o próximo número da pessoa")
    void cria() {
        when(repo.maxNumero("u")).thenReturn(7);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        var it = service.criarManual("u", new MeuTrabalhoService.ManualRequest(" Apoio ao suporte ", "2026-12-17", 1.25, "Java", "ligação"));
        assertEquals("MEU-8", it.chave());
        assertEquals("Apoio ao suporte", it.titulo());
        assertEquals("Fora do Jira", it.tipo());
        assertEquals(1.3, it.horas());
        assertTrue(it.manual());
    }

    @Test
    @DisplayName("valida nome, data, horas e stack")
    void valida() {
        assertThrows(ResponseStatusException.class, () -> service.criarManual("u", new MeuTrabalhoService.ManualRequest("", "2026-12-17", 1.0, "", "")));
        assertThrows(ResponseStatusException.class, () -> service.criarManual("u", new MeuTrabalhoService.ManualRequest("x", "17/12", 1.0, "", "")));
        assertThrows(ResponseStatusException.class, () -> service.criarManual("u", new MeuTrabalhoService.ManualRequest("x", "2026-12-17", -1.0, "", "")));
        assertThrows(ResponseStatusException.class, () -> service.criarManual("u", new MeuTrabalhoService.ManualRequest("x", "2026-12-17", 1.0, "Cobol", "")));
    }

    @Test
    @DisplayName("só altera e exclui as da própria pessoa")
    void dono() {
        when(repo.findByUserIdAndNumero("outra", 3)).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class, () -> service.excluirManual("outra", "MEU-3"));
        assertThrows(ResponseStatusException.class, () -> service.alterarManual("u", "VD-3", new MeuTrabalhoService.ManualRequest("x", "2026-12-17", 1.0, "", "")));
        verify(repo, never()).delete(any());
    }

    @Test
    @DisplayName("entra na lista do período junto com as issues e soma no total")
    void naLista() {
        var jira = new MeuTrabalhoService.Resultado("2026-12-01", "2026-12-17", 2.0, false, "", List.of(
                new MeuTrabalhoService.Item("VD-1", "A", "Bug", 2.0, "2026-12-10", "", "")));
        var m = MeuTrabalhoManual.builder().numero(1).titulo("Reunião").data(LocalDate.of(2026, 12, 15)).horas(new BigDecimal("1.5")).build();
        var r = MeuTrabalhoService.comManuais(jira, List.of(m));
        assertEquals(3.5, r.horasTotais());
        assertEquals("MEU-1", r.itens().get(0).chave());
        assertTrue(r.itens().get(0).manual());
        assertFalse(r.itens().get(1).manual());
    }

    @Test
    @DisplayName("observação de issue não aceita chave MEU-")
    void notaNaoEmManual() {
        assertThrows(ResponseStatusException.class, () -> service.salvarNota("u", "MEU-1", new MeuTrabalhoService.NotaRequest("", "x")));
    }
}
