package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoConfig;
import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.DiscrepanciaAvisoConfigRepository;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@DisplayName("MeusAvisosService - Minhas squads (por pessoa) e a visão só leitura do administrador")
class MeusAvisosServiceTest {

    @Mock MembershipService membershipService;
    @Mock SquadRepository squadRepository;
    @Mock SquadChatService chatService;
    @Mock JiraIdentityService jiraIdentityService;
    @Mock DiscrepanciaAvisoConfigRepository discrepanciaRepository;
    @Mock ProjectMemberRoleRepository roleRepository;
    User ana;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        ana = new User();
        ana.setId("ana");
        when(squadRepository.findById(anyString())).thenReturn(Optional.empty());
        when(chatService.status(anyString())).thenAnswer(i -> new SquadChatService.Status(i.getArgument(0), false, null, null, null, null));
    }

    private MeusAvisosService service(boolean horas, boolean discrepancias) {
        return new MeusAvisosService(membershipService, squadRepository, chatService, jiraIdentityService, discrepanciaRepository,
                roleRepository, horas, discrepancias);
    }

    private static MembershipDto vinculo(String squad, boolean leadership) {
        return new MembershipDto(squad, "Projeto " + squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    private static SquadChatService.Status chat(String squad) {
        return new SquadChatService.Status(squad, true, "1234", null, null, null);
    }

    @Test
    @DisplayName("Uma linha por squad com vínculo, na ordem dos vínculos, com os booleanos de cada squad")
    void minhasSquads() {
        when(membershipService.membershipsOf(ana)).thenReturn(List.of(vinculo("SQ2", true), vinculo("SQ1", false), vinculo("sq1", false)));
        when(squadRepository.findById("SQ2")).thenReturn(Optional.of(Squad.builder().id("SQ2").name("Squad Dois").jiraProjectKey("DOIS").build()));
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(Squad.builder().id("SQ1").name("Squad Um").jiraProjectKey(" ").build()));
        when(chatService.status("SQ2")).thenReturn(chat("SQ2"));
        when(jiraIdentityService.contaNaSquad("ana", "SQ1")).thenReturn("acc");

        var r = service(true, false).minhasSquads(ana);

        assertTrue(r.horasEnvioAtivo());
        assertFalse(r.discrepanciasEnvioAtivo());
        assertEquals(2, r.squads().size()); // "sq1" repetido (sem caixa) não vira outra linha
        var dois = r.squads().get(0);
        assertEquals(new MeusAvisosService.MinhaSquad("SQ2", "Squad Dois", "DOIS", true, true, true, false), dois);
        var um = r.squads().get(1);
        assertEquals(new MeusAvisosService.MinhaSquad("SQ1", "Squad Um", null, false, false, false, true), um);
    }

    @Test
    @DisplayName("Envio de horas desligado no servidor: horasParaLideranca falso mesmo com projeto do Jira")
    void horasDesligado() {
        when(membershipService.membershipsOf(ana)).thenReturn(List.of(vinculo("SQ2", true)));
        when(squadRepository.findById("SQ2")).thenReturn(Optional.of(Squad.builder().id("SQ2").name("Dois").jiraProjectKey("DOIS").build()));

        var r = service(false, true).minhasSquads(ana);

        assertFalse(r.squads().get(0).horasParaLideranca());
        assertFalse(r.horasEnvioAtivo());
        assertTrue(r.discrepanciasEnvioAtivo());
    }

    @Test
    @DisplayName("Squad sem cadastro em squads usa o nome do vínculo")
    void semCadastro() {
        when(membershipService.membershipsOf(ana)).thenReturn(List.of(vinculo("SQ7", false)));
        var s = service(true, true).minhasSquads(ana).squads().get(0);
        assertEquals("Projeto SQ7", s.name());
        assertNull(s.key());
        assertFalse(s.horasParaLideranca());
    }

    @Test
    @DisplayName("Administrador sem vínculo recebe lista vazia")
    void adminSemVinculo() {
        User admin = new User();
        admin.setId("adm");
        admin.setRole("ADMIN");
        when(membershipService.membershipsOf(admin)).thenReturn(List.of());
        assertTrue(service(true, true).minhasSquads(admin).squads().isEmpty());
    }

    @Test
    @DisplayName("Administração: todas as squads por nome, Chat, horas, discrepâncias (ou null) e quantas lideranças")
    void todasAsSquads() {
        when(squadRepository.findAll()).thenReturn(List.of(
                Squad.builder().id("Z1").name("Zeta").jiraProjectKey("ZETA").build(),
                Squad.builder().id("A1").name("Ágil").jiraProjectKey(null).build(),
                Squad.builder().id("B1").name("beta").jiraProjectKey("BETA").build()));
        when(chatService.status("ZETA")).thenReturn(chat("ZETA"));
        when(chatService.status("Z1")).thenReturn(chat("Z1"));
        when(discrepanciaRepository.findAll()).thenReturn(List.of(DiscrepanciaAvisoConfig.builder().squadId("Z1").ativo(true)
                .canalChat(true).canalSino(false).hora("09:00").frequencia("SEMANAL").build()));
        when(roleRepository.findLeadershipRows()).thenReturn(List.of(
                role("ZETA", "u1"), role("zeta", "u2"), role("Z1", "u1"), role("ZETA", null), role("BETA", "u3")));

        var r = service(true, false).todasAsSquads();

        assertEquals(List.of("Ágil", "beta", "Zeta"), r.squads().stream().map(MeusAvisosService.AdminSquad::name).toList());
        var zeta = r.squads().get(2);
        assertTrue(zeta.chatConfigurado());
        assertTrue(zeta.horasDigestAtivo());
        assertEquals(new MeusAvisosService.AdminDiscrepancias(true, true, false, "09:00", "SEMANAL"), zeta.discrepancias());
        assertEquals(2, zeta.liderancas()); // u1 e u2; linha sem pessoa não conta
        var agil = r.squads().get(0);
        assertFalse(agil.horasDigestAtivo()); // sem projeto do Jira
        assertNull(agil.discrepancias());
        assertEquals(0, agil.liderancas());
        assertEquals(1, r.squads().get(1).liderancas());
        assertTrue(r.horasEnvioAtivo());
        assertFalse(r.discrepanciasEnvioAtivo());
    }

    private static ProjectMemberRole role(String project, String userId) {
        ProjectMemberRole r = new ProjectMemberRole();
        r.setProjectId(project);
        r.setUserId(userId);
        r.setLeadership(true);
        return r;
    }
}
