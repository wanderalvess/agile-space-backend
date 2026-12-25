package com.agilespace.backend.service;

import com.agilespace.backend.domain.NotificationPreference;
import com.agilespace.backend.repository.NotificationPreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("Central de notificações: catálogo, preferências e filtro do envio")
class NotificationPreferenceServiceTest {

    NotificationPreferenceRepository repository;
    NotificationPreferenceService service;

    @BeforeEach
    void setup() {
        repository = mock(NotificationPreferenceRepository.class);
        service = new NotificationPreferenceService(repository, mock(com.agilespace.backend.repository.PushPreferenceRepository.class));
        when(repository.findByUserId(any())).thenReturn(List.of());
    }

    private static NotificationPreferenceService.Item item(List<NotificationPreferenceService.Item> l, String tipo) {
        return l.stream().filter(i -> i.tipo().equals(tipo)).findFirst().orElseThrow();
    }

    // ------------------------------------------------------------ catálogo

    @Test
    @DisplayName("Cada chave de deduplicação que os gatilhos usam cai no tipo certo")
    void chavesReais() {
        assertEquals("POKER", NotificationCatalog.porDedupeKey("POKER_ASYNC:room1").orElseThrow().chave());
        assertEquals("RETRO_ACAO", NotificationCatalog.porDedupeKey("RETRO_ACTION:c1:u1").orElseThrow().chave());
        assertEquals("PLANO_TAREFA", NotificationCatalog.porDedupeKey("PLAN_TASK:t1:u1").orElseThrow().chave());
        assertEquals("ANUNCIO", NotificationCatalog.porDedupeKey("ANNOUNCEMENT:9").orElseThrow().chave());
        assertEquals("CONVITE", NotificationCatalog.porDedupeKey("INVITE:tok").orElseThrow().chave());
        assertEquals("VINCULO_PEDIDO", NotificationCatalog.porDedupeKey("LINK_REQUEST_CREATED:r1").orElseThrow().chave());
        assertEquals("VINCULO_RESPOSTA", NotificationCatalog.porDedupeKey("LINK_REQUEST_DECIDED:r1").orElseThrow().chave());
        assertEquals("SUPORTE", NotificationCatalog.porDedupeKey("SUPPORT_REPLY:x").orElseThrow().chave());
        for (String k : List.of("JIRA_HOURS:SQ:2026-12-11", "JIRA_HOURS_ALL:u:2026-12-11", "JIRA_HOURS_NOW:SQ:d:1", "SPRINT_RISK:SQ:1:sig")) {
            assertEquals("HORAS", NotificationCatalog.porDedupeKey(k).orElseThrow().chave(), k);
        }
        assertEquals("DISCREPANCIAS", NotificationCatalog.porDedupeKey("DISCREPANCIA_PESSOAL:SQ:u:2026-12-11").orElseThrow().chave());
        assertEquals("DISCREPANCIAS", NotificationCatalog.porDedupeKey("DISCREPANCIA_AVISO:SQ:2026-12-11").orElseThrow().chave());
        assertTrue(NotificationCatalog.porDedupeKey(null).isEmpty());
        assertTrue(NotificationCatalog.porDedupeKey("OUTRA:coisa").isEmpty());
    }

    @Test
    @DisplayName("Os 4 tipos de sala/portal e as ações da sprint são opcionais; essenciais e gerenciados em outra tela não se desligam aqui")
    void naturezas() {
        List<String> opcionais = NotificationCatalog.TIPOS.stream().filter(NotificationCatalog.Tipo::opcional).map(NotificationCatalog.Tipo::chave).toList();
        assertEquals(List.of("POKER", "RETRO_ACAO", "PLANO_TAREFA", "ANUNCIO", "NOTA_LEMBRETE", "RETROSPECTIVA_ANO", "NOSSO_ANO", "ACOES", "ESCOPO"), opcionais);
        assertEquals("ACOES", NotificationCatalog.porDedupeKey("ACOES_AVISO:SQ1:2026-12-09").orElseThrow().chave());
        assertTrue(NotificationCatalog.TIPOS.stream().filter(NotificationCatalog.Tipo::essencial).allMatch(t -> t.gerenciadoEm() == null));
        assertEquals(NotificationCatalog.TIPOS.size(), NotificationCatalog.TIPOS.stream().map(NotificationCatalog.Tipo::chave).distinct().count());
    }

    // ------------------------------------------------------------ preferências

    @Test
    @DisplayName("Sem preferência tudo vem ligado; o que a pessoa desligou aparece desligado só nos opcionais")
    void listar() {
        when(repository.findByUserId("ana")).thenReturn(List.of(
                NotificationPreference.builder().userId("ana").tipo("POKER").ativo(false).build(),
                NotificationPreference.builder().userId("ana").tipo("CONVITE").ativo(false).build())); // lixo no banco: essencial segue ligado
        var l = service.listar("ana");
        assertFalse(item(l, "POKER").ativo());
        assertTrue(item(l, "RETRO_ACAO").ativo());
        assertTrue(item(l, "CONVITE").ativo());
        assertTrue(item(l, "CONVITE").essencial());
        assertEquals("minhas-squads", item(l, "HORAS").gerenciadoEm());
        assertEquals("minhas-squads", item(l, "DISCREPANCIAS").gerenciadoEm());
        assertEquals("Só para a liderança. Você escolhe por squad em Minhas squads, logo abaixo.", item(l, "HORAS").descricao());
        assertEquals("Itens sem estimativa, parados ou sem responsável. Você escolhe por squad em Minhas squads, logo abaixo.",
                item(l, "DISCREPANCIAS").descricao());
        assertTrue(item(l, "HORAS").ativo());
    }

    @Test
    @DisplayName("Desligar grava a escolha; religar apaga a linha")
    void definir() {
        service.definir("ana", "poker", false);
        ArgumentCaptor<NotificationPreference> cap = ArgumentCaptor.forClass(NotificationPreference.class);
        verify(repository).save(cap.capture());
        assertEquals("POKER", cap.getValue().getTipo());
        assertFalse(cap.getValue().isAtivo());

        service.definir("ana", "POKER", true);
        verify(repository).deleteById(new NotificationPreference.Pk("ana", "POKER"));
    }

    @Test
    @DisplayName("Essencial, gerenciado em outra tela, desconhecido e valor ausente são recusados")
    void recusas() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.definir("ana", "CONVITE", false)).getStatusCode());
        ResponseStatusException horas = assertThrows(ResponseStatusException.class, () -> service.definir("ana", "HORAS", false));
        assertEquals(HttpStatus.BAD_REQUEST, horas.getStatusCode());
        assertEquals("Este aviso é escolhido por squad, em Minhas squads.", horas.getReason());
        assertEquals("Este aviso é escolhido por squad, em Minhas squads.",
                assertThrows(ResponseStatusException.class, () -> service.definir("ana", "DISCREPANCIAS", true)).getReason());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> service.definir("ana", "INVENTADO", false)).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> service.definir("ana", null, false)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.definir("ana", "POKER", null)).getStatusCode());
        verify(repository, never()).save(any());
        verify(repository, never()).deleteById(any());
    }

    // ------------------------------------------------------------ filtro do envio

    @Test
    @DisplayName("Quem desligou o tipo sai dos destinatários; tipo essencial, gerenciado ou desconhecido nunca é filtrado")
    void filtro() {
        when(repository.findUserIdsWithDisabled("POKER", List.of("ana", "bob"))).thenReturn(List.of("ana"));
        assertEquals(Set.of("ana"), service.desligaramPara("POKER_ASYNC:r1", List.of("ana", "bob")));

        assertEquals(Set.of(), service.desligaramPara("INVITE:tok", List.of("ana")));
        assertEquals(Set.of(), service.desligaramPara("JIRA_HOURS:SQ:d", List.of("ana")));
        assertEquals(Set.of(), service.desligaramPara("DISCREPANCIA_PESSOAL:SQ:u:d", List.of("ana")));
        assertEquals(Set.of(), service.desligaramPara(null, List.of("ana")));
        verify(repository, never()).findUserIdsWithDisabled(eq("CONVITE"), any());
    }
}
