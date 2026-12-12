package com.agilespace.backend.service;

import com.agilespace.backend.domain.ProjectMemberRole;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMemberExclusion;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.ProjectMemberRoleRepository;
import com.agilespace.backend.repository.SquadMemberExclusionRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TeamRosterSyncTest {

    private static final String SQ = "SQ1";

    private SquadMemberRepository memberRepository;
    private ProjectMemberRoleRepository pmrRepository;
    private SquadMemberExclusionRepository exclusionRepository;
    private UserRepository userRepository;
    private TeamRosterSync sync;

    private final List<SquadMember> roster = new ArrayList<>();
    private final List<ProjectMemberRole> pmr = new ArrayList<>();
    private final List<SquadMemberExclusion> exclusions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        memberRepository = mock(SquadMemberRepository.class);
        pmrRepository = mock(ProjectMemberRoleRepository.class);
        exclusionRepository = mock(SquadMemberExclusionRepository.class);
        userRepository = mock(UserRepository.class);
        when(memberRepository.findBySquadIdOrderByDisplayNameAsc(SQ)).thenAnswer(i -> new ArrayList<>(roster));
        when(pmrRepository.findByProjectId(SQ)).thenAnswer(i -> new ArrayList<>(pmr));
        when(exclusionRepository.findBySquadId(SQ)).thenAnswer(i -> new ArrayList<>(exclusions));
        when(userRepository.findById(any())).thenReturn(Optional.empty());
        when(memberRepository.save(any(SquadMember.class))).thenAnswer(i -> i.getArgument(0));
        sync = new TeamRosterSync(memberRepository, pmrRepository, exclusionRepository, userRepository, null);
    }

    private static ProjectMemberRole row(String role, String jira, String email, boolean lead, String source) {
        return ProjectMemberRole.builder().id(java.util.UUID.randomUUID().toString()).projectId(SQ).roleName(role)
                .roleKey(role.toUpperCase().replace(' ', '_')).jiraAccountId(jira).email(email)
                .displayName("Pessoa " + (jira != null ? jira : email)).isLeadership(lead).source(source)
                .updatedAt(LocalDateTime.now()).build();
    }

    private static SquadMember member(String key, String email, String role) {
        return SquadMember.builder().dbId(SQ + "_" + key).squadId(SQ).jiraAccountId(key).email(email)
                .displayName("Pessoa " + key).role(role).capacityHoursPerDay(6.0).build();
    }

    private List<SquadMember> saved() {
        ArgumentCaptor<SquadMember> c = ArgumentCaptor.forClass(SquadMember.class);
        verify(memberRepository, atLeast(0)).save(c.capture());
        return c.getAllValues();
    }

    @Test
    @DisplayName("Quem está no cadastro sem linha de horas ganha a linha, com o papel do cadastro e a chave do Jira")
    void createsRosterRowForPmrWithoutOne() {
        pmr.add(row("QA", "acc-1", "a@x.com", false, "JIRA"));

        TeamRosterSync.Result r = sync.reconcile(SQ);

        assertEquals(1, r.created());
        SquadMember m = saved().get(0);
        assertEquals(SQ + "_acc-1", m.getDbId());
        assertEquals("acc-1", m.getJiraAccountId());
        assertEquals("QA", m.getRole());
        assertEquals("a@x.com", m.getEmail());
        assertNull(m.getCapacityHoursPerDay(), "capacidade fica no padrão da squad");
    }

    @Test
    @DisplayName("Sem conta do Jira a chave é o e-mail; sem e-mail, manual-squad-nome")
    void keyFallsBackToEmailThenManual() {
        pmr.add(row("Developer", null, "B@X.com ", false, "INVITE"));
        ProjectMemberRole semNada = row("SME", null, null, false, "MANUAL");
        semNada.setDisplayName("Ana Lúcia");
        pmr.add(semNada);

        sync.reconcile(SQ);

        Map<String, SquadMember> byKey = saved().stream().collect(Collectors.toMap(SquadMember::getJiraAccountId, Function.identity()));
        assertTrue(byKey.containsKey("b@x.com"));
        assertTrue(byKey.containsKey("manual-SQ1-ana-lucia"));
    }

    @Test
    @DisplayName("Conta vinculada sem Jira na linha do cadastro: usa a conta do Jira da pessoa")
    void usesLinkedUserJiraAccount() {
        ProjectMemberRole r = row("Developer", null, null, false, "CLAIM");
        r.setUserId("uid-9");
        pmr.add(r);
        when(userRepository.findById("uid-9")).thenReturn(Optional.of(User.builder().id("uid-9").jiraAccountId("acc-9").email("n@x.com").name("Nina").build()));

        sync.reconcile(SQ);

        SquadMember m = saved().get(0);
        assertEquals("acc-9", m.getJiraAccountId());
        assertEquals("n@x.com", m.getEmail());
    }

    @Test
    @DisplayName("Papel divergente: o roster passa a ter o papel do cadastro; horas e demais campos ficam")
    void alignsDivergentRole() {
        roster.add(member("acc-1", null, "Developer"));
        pmr.add(row("Tech Lead", "acc-1", null, true, null));

        TeamRosterSync.Result r = sync.reconcile(SQ);

        assertEquals(0, r.created());
        assertEquals(1, r.roleAligned());
        assertEquals("Tech Lead", roster.get(0).getRole());
        assertEquals(6.0, roster.get(0).getCapacityHoursPerDay());
    }

    @Test
    @DisplayName("Casa pelo e-mail quando a linha do roster tem outra chave")
    void matchesByEmail() {
        roster.add(member("b@x.com", "b@x.com", "QA"));
        pmr.add(row("QA", "acc-2", "b@x.com", false, "JIRA"));

        TeamRosterSync.Result r = sync.reconcile(SQ);

        assertEquals(new TeamRosterSync.Result(0, 0), r);
        verify(memberRepository, never()).save(any());
    }

    @Test
    @DisplayName("Duas linhas no cadastro para a mesma pessoa: uma linha de horas, com o papel de gestão")
    void onePersonTwoRolesGetsOneRowWithPrimaryRole() {
        pmr.add(row("Developer", "acc-3", null, false, "JIRA"));
        pmr.add(row("People Lead", "acc-3", null, true, "MANUAL"));

        sync.reconcile(SQ);

        List<SquadMember> s = saved();
        assertEquals(1, s.size());
        assertEquals("People Lead", s.get(0).getRole());
    }

    @Test
    @DisplayName("Mesma pessoa por chaves diferentes (conta vinculada x só Jira): uma linha, papel de gestão, em qualquer ordem")
    void samePersonDifferentKeysAnyOrder() {
        for (boolean leadFirst : new boolean[]{true, false}) {
            setUp();
            roster.clear(); pmr.clear();
            when(userRepository.findById("uid-d")).thenReturn(Optional.of(User.builder().id("uid-d").jiraAccountId("jira-davi").email("davi@x.com").name("Davi").build()));
            ProjectMemberRole dev = row("Developer", null, null, false, null);
            dev.setUserId("uid-d");
            ProjectMemberRole pl = row("People Lead", "jira-davi", null, true, "MANUAL");
            if (leadFirst) { pmr.add(pl); pmr.add(dev); } else { pmr.add(dev); pmr.add(pl); }

            TeamRosterSync.Result r = sync.reconcile(SQ);

            assertEquals(1, r.created(), "ordem leadFirst=" + leadFirst);
            assertEquals(0, r.roleAligned());
            List<SquadMember> s = saved();
            assertEquals("People Lead", s.get(s.size() - 1).getRole(), "ordem leadFirst=" + leadFirst);
            assertEquals("jira-davi", s.get(0).getJiraAccountId());
        }
    }

    @Test
    @DisplayName("Reconhecida só pelo nome: não duplica, alinha o papel, liga as chaves e a Equipe a mostra no time")
    void nameOnlyMatchIsLinkedAndShownInTeam() {
        SquadMember jiraRow = SquadMember.builder().dbId(SQ + "_JIRAUSER123").squadId(SQ).jiraAccountId("JIRAUSER123")
                .displayName("Bruna Alves").role("Developer").build();
        roster.add(jiraRow);
        ProjectMemberRole invite = ProjectMemberRole.builder().id("p1").projectId(SQ).roleName("QA").roleKey("QA")
                .displayName("Bruna Alves").email("bruna@x.com").source("INVITE").updatedAt(LocalDateTime.now()).build();
        pmr.add(invite);
        when(pmrRepository.save(any(ProjectMemberRole.class))).thenAnswer(i -> i.getArgument(0));

        TeamRosterSync.Result r = sync.reconcile(SQ);

        assertEquals(0, r.created());
        assertEquals(1, r.roleAligned());
        assertEquals("QA", jiraRow.getRole());
        assertEquals("bruna@x.com", jiraRow.getEmail(), "roster ganha o e-mail do cadastro");
        assertEquals("JIRAUSER123", invite.getJiraAccountId(), "cadastro ganha a conta do Jira do roster");

        // Mesmo sem as chaves ligadas, a leitura da Equipe reconhece pelo nome.
        SquadMember semEmail = SquadMember.builder().dbId(SQ + "_JIRAUSER9").squadId(SQ).jiraAccountId("JIRAUSER9")
                .displayName("Caio Lima").role("Developer").build();
        ProjectMemberRole caio = ProjectMemberRole.builder().id("p2").projectId(SQ).roleName("Tech Lead").roleKey("TECH_LEAD")
                .displayName("Caio Lima").email("caio@x.com").isLeadership(true).updatedAt(LocalDateTime.now()).build();
        pmr.clear();
        pmr.add(caio);
        SquadMember view = sync.view(SQ, List.of(semEmail)).get(0);
        assertTrue(view.getInTeam());
        assertEquals("Tech Lead", view.getRole());
    }

    @Test
    @DisplayName("Papel trocado à mão ganha do que veio do Jira no mesmo nível")
    void manualWinsTie() {
        roster.add(member("acc-4", null, "Developer"));
        pmr.add(row("Developer", "acc-4", null, false, "JIRA"));
        pmr.add(row("QA", "acc-4", null, false, "MANUAL"));

        sync.reconcile(SQ);

        assertEquals("QA", roster.get(0).getRole());
    }

    @Test
    @DisplayName("Tribe Lead e quem foi removido à mão não ganham linha de horas")
    void skipsTribeLeadAndExcluded() {
        pmr.add(row("Tribe Lead", "acc-5", null, true, "JIRA"));
        pmr.add(row("Developer", "acc-6", null, false, "JIRA"));
        exclusions.add(SquadMemberExclusion.builder().dbId(SQ + "_ACC-6").squadId(SQ).jiraAccountId("ACC-6").build());

        TeamRosterSync.Result r = sync.reconcile(SQ);

        assertEquals(0, r.created());
        verify(memberRepository, never()).save(any());
    }

    @Test
    @DisplayName("Quem está só no roster (veio do Jira) não é mexido")
    void rosterOnlyPeopleUntouched() {
        roster.add(member("acc-7", null, "Developer"));
        pmr.add(row("QA", "acc-8", null, false, "JIRA"));

        sync.reconcile(SQ);

        assertEquals("Developer", roster.get(0).getRole());
    }

    @Test
    @DisplayName("Rodar de novo não muda nada (idempotente)")
    void idempotent() {
        pmr.add(row("QA", "acc-1", null, false, "JIRA"));
        sync.reconcile(SQ);
        roster.addAll(saved());
        clearInvocations(memberRepository);

        assertEquals(new TeamRosterSync.Result(0, 0), sync.reconcile(SQ));
        verify(memberRepository, never()).save(any());
    }

    @Test
    @DisplayName("Leitura da Equipe: papel do cadastro, inTeam marca quem tem papel no time, e nada é gravado")
    void viewOverlaysRoleAndFlagsInTeam() {
        SquadMember noTime = member("acc-1", null, "Tech Lead");
        SquadMember soJira = member("acc-2", null, "Developer");
        pmr.add(row("Product Owner", "acc-1", null, true, "MANUAL"));

        List<SquadMember> out = sync.view(SQ, List.of(noTime, soJira));

        assertEquals("Product Owner", out.get(0).getRole());
        assertTrue(out.get(0).getInTeam());
        assertEquals("Developer", out.get(1).getRole());
        assertFalse(out.get(1).getInTeam());
        assertEquals("Tech Lead", noTime.getRole(), "a entidade não é alterada");
        verify(memberRepository, never()).save(any());
    }
}
