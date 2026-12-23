package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.service.SquadCalendarService.Calendar;
import com.agilespace.backend.service.SquadMetricasPessoaisService.MeuTrabalho;
import com.agilespace.backend.service.SquadMetricasPessoaisService.Precisao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("SquadMetricasPessoaisService - O que está comigo? e Estamos estimando bem?")
class SquadMetricasPessoaisServiceTest {

    // seg 7/12 a sex 18/12; hoje = sex 11/12 => restam 5 dias úteis (14 a 18)
    static final LocalDate START = LocalDate.of(2026, 12, 7);
    static final LocalDate END = LocalDate.of(2026, 12, 18);
    static final LocalDate TODAY = LocalDate.of(2026, 12, 11);

    SquadService squadService;
    SquadAccessService access;
    SquadCockpitService cockpit;
    UserRepository users;
    SquadMetricasPessoaisService service;

    @BeforeEach
    void setup() {
        squadService = mock(SquadService.class);
        access = mock(SquadAccessService.class);
        cockpit = mock(SquadCockpitService.class);
        users = mock(UserRepository.class);
        service = new SquadMetricasPessoaisService(squadService, access, cockpit, users);
        when(squadService.getSquad("SQ1")).thenReturn(Optional.of(new Squad()));
        when(access.matchesSquad(eq("SQ1"), anyString(), any())).thenReturn(true);
        User dev = new User();
        dev.setId("dev");
        dev.setJiraAccountId("Acc-Dev");
        when(users.findById("dev")).thenReturn(Optional.of(dev));
        User semJira = new User();
        semJira.setId("semjira");
        when(users.findById("semjira")).thenReturn(Optional.of(semJira));
    }

    private static SquadIssueSnapshot issue(String key, String cat, Integer estH, Integer logH, Integer remH, String assignee, String type) {
        return SquadIssueSnapshot.builder().jiraKey(key).title("Título " + key).type(type)
                .status(cat.equals("done") ? "Done" : cat.equals("new") ? "To Do" : "In Progress").statusCategory(cat)
                .estimateSec(estH == null ? null : estH * 3600L).loggedSec(logH == null ? null : logH * 3600L)
                .remainingSec(remH == null ? null : remH * 3600L).assigneeId(assignee).assigneeName(assignee).build();
    }

    private static SquadCockpitService.Inputs inputs(List<SquadIssueSnapshot> issues, List<SquadMember> roster, List<SquadWorklogDay> wl) {
        return new SquadCockpitService.Inputs("SQ1", "42", "Sprint 42", TODAY, START, END, Calendar.empty(), issues, List.of(), true,
                List.of(), roster, 6.0, wl, List.of(), new HashMap<>(), new ArrayList<>(issues), true);
    }

    private static SquadMember membro(String acc, Double cap) {
        return SquadMember.builder().squadId("SQ1").jiraAccountId(acc).displayName(acc).role("Developer").capacityHoursPerDay(cap).build();
    }

    private static SquadWorklogDay lanc(String acc, LocalDate dia, long horas) {
        return SquadWorklogDay.builder().squadId("SQ1").authorId(acc).workDay(dia).seconds(horas * 3600).build();
    }

    // ------------------------------------------------------------ O que está comigo?

    @Test
    @DisplayName("Só os itens do próprio usuário (id do Jira sem diferenciar maiúsculas), abertos antes dos concluídos")
    void soOsMeus() {
        var in = inputs(List.of(
                issue("A-1", "done", 4, 5, null, "acc-dev", "Task"),
                issue("A-2", "new", 6, null, 6, "ACC-DEV", "Task"),
                issue("A-3", "indeterminate", 8, 2, 4, "acc-dev", "Bug"),
                issue("A-4", "indeterminate", 8, 2, 8, "colega", "Task")), List.of(membro("acc-dev", 6.0)), List.of());
        MeuTrabalho m = SquadMetricasPessoaisService.computeMeuTrabalho(in, "Acc-Dev");
        assertEquals(List.of("A-3", "A-2", "A-1"), m.itens().stream().map(SquadMetricasPessoaisService.MeuItem::chave).toList());
        assertEquals(1, m.aFazer());
        assertEquals(1, m.emAndamento());
        assertEquals(1, m.concluidos());
        assertEquals(10.0, m.horasRestantes());
        assertFalse(m.itens().stream().anyMatch(i -> i.chave().equals("A-4")), "item do colega não aparece");
    }

    @Test
    @DisplayName("Carga: 10 h restantes para 6 dias (hoje conta) x 6 h = 36 h livres => 27,8% e folga; muitas horas => sobrecarga")
    void cargaESinal() {
        var folga = SquadMetricasPessoaisService.computeMeuTrabalho(
                inputs(List.of(issue("A-1", "indeterminate", 10, 0, 10, "acc-dev", "Task")), List.of(membro("acc-dev", 6.0)), List.of()), "acc-dev");
        assertEquals(6, folga.diasUteisRestantes());
        assertEquals(36.0, folga.horasLivres());
        assertEquals(27.8, folga.cargaPercentual());
        assertEquals("folga", folga.sinal());
        assertTrue(folga.leitura().contains("há folga"), folga.leitura());

        var sobre = SquadMetricasPessoaisService.computeMeuTrabalho(
                inputs(List.of(issue("A-1", "indeterminate", 50, 0, 50, "acc-dev", "Task")), List.of(membro("acc-dev", 6.0)), List.of()), "acc-dev");
        assertEquals("sobrecarga", sobre.sinal());
        assertTrue(sobre.leitura().contains("não cabe"), sobre.leitura());
    }

    @Test
    @DisplayName("Horas lançadas: só as minhas, de dentro da sprint e até hoje")
    void horasLancadas() {
        var in = inputs(List.of(issue("A-1", "indeterminate", 10, 0, 10, "acc-dev", "Task")), List.of(membro("acc-dev", 6.0)), List.of(
                lanc("acc-dev", LocalDate.of(2026, 12, 8), 5), lanc("ACC-DEV", LocalDate.of(2026, 12, 10), 3),
                lanc("acc-dev", LocalDate.of(2026, 12, 14), 7),   // futuro
                lanc("acc-dev", LocalDate.of(2026, 12, 1), 9),    // antes da sprint
                lanc("colega", LocalDate.of(2026, 12, 9), 8)));
        assertEquals(8.0, SquadMetricasPessoaisService.computeMeuTrabalho(in, "acc-dev").horasLancadas());
    }

    @Test
    @DisplayName("Quem não lança horas (fora do roster): vê os itens, sem carga nem horas")
    void foraDoRoster() {
        MeuTrabalho m = SquadMetricasPessoaisService.computeMeuTrabalho(
                inputs(List.of(issue("A-1", "indeterminate", 10, 0, 10, "acc-dev", "Task")), List.of(), List.of()), "acc-dev");
        assertFalse(m.temHoras());
        assertNull(m.cargaPercentual());
        assertNull(m.horasLancadas());
        assertEquals(1, m.itens().size());
        assertTrue(m.contaJiraCadastrada());
    }

    @Test
    @DisplayName("Itens fora do normal vêm marcados e sem estimativa é apontado")
    void foraDoNormal() {
        var in = inputs(List.of(issue("A-1", "indeterminate", null, 0, null, "acc-dev", "Task"),
                issue("A-2", "indeterminate", 8, 12, 2, "acc-dev", "Task"),
                issue("A-3", "new", 8, null, 8, "acc-dev", "Task")), List.of(membro("acc-dev", 6.0)), List.of());
        MeuTrabalho m = SquadMetricasPessoaisService.computeMeuTrabalho(in, "acc-dev");
        var a1 = m.itens().stream().filter(i -> i.chave().equals("A-1")).findFirst().orElseThrow();
        var a2 = m.itens().stream().filter(i -> i.chave().equals("A-2")).findFirst().orElseThrow();
        var a3 = m.itens().stream().filter(i -> i.chave().equals("A-3")).findFirst().orElseThrow();
        assertTrue(a1.foraDoNormal().contains("Sem estimativa"));
        assertTrue(a2.foraDoNormal().contains("Horas acima do estimado"));
        assertTrue(a3.foraDoNormal().isEmpty());
        assertTrue(m.leitura().contains("2 itens têm algo fora do normal"), m.leitura());
    }

    @Test
    @DisplayName("Sem itens abertos não há carga nem sinal (nada de folga por não ter o que fazer)")
    void semItensAbertosSemCarga() {
        MeuTrabalho m = SquadMetricasPessoaisService.computeMeuTrabalho(inputs(List.of(issue("A-1", "done", 4, 4, null, "acc-dev", "Task")),
                List.of(membro("acc-dev", 6.0)), List.of()), "acc-dev");
        assertNull(m.cargaPercentual());
        assertNull(m.sinal());
        assertEquals(36.0, m.horasLivres());
    }

    @Test
    @DisplayName("Números com vírgula decimal no texto, como nos cartões")
    void virgulaNaLeitura() {
        List<SquadIssueSnapshot> is = new ArrayList<>();
        for (int i = 0; i < 2; i++) is.add(issue("N-" + i, "done", 10, 13, null, "a", "Task"));
        is.add(issue("N-9", "done", 10, 14, null, "a", "Task")); // 40 h / 30 h = 133,3%
        Precisao p = SquadMetricasPessoaisService.computePrecisao(inputs(is, List.of(), List.of()));
        assertTrue(p.leitura().contains("133,3%"), p.leitura());
        assertFalse(p.leitura().matches(".*\\d\\.\\d%.*"), p.leitura());
    }

    @Test
    @DisplayName("Sem itens, ou tudo concluído: leitura própria")
    void leituras() {
        assertEquals("Você não tem itens atribuídos na sprint ativa.",
                SquadMetricasPessoaisService.computeMeuTrabalho(inputs(List.of(), List.of(), List.of()), "acc-dev").leitura());
        assertEquals("Tudo o que está com você na sprint já foi concluído.",
                SquadMetricasPessoaisService.computeMeuTrabalho(inputs(List.of(issue("A-1", "done", 4, 4, null, "acc-dev", "Task")),
                        List.of(), List.of()), "acc-dev").leitura());
    }

    @Test
    @DisplayName("Sem conta do Jira: avisa e não devolve itens; fora da squad: 403")
    void semJiraEForaDaSquad() {
        when(cockpit.loadInputs(any(), eq("SQ1"), eq(true), any())).thenReturn(inputs(List.of(issue("A-1", "new", 4, null, 4, "acc-dev", "Task")), List.of(), List.of()));
        MeuTrabalho m = service.meuTrabalho("SQ1", "semjira", "USER", TODAY);
        assertFalse(m.contaJiraCadastrada());
        assertTrue(m.itens().isEmpty());
        assertTrue(m.leitura().contains("Meu perfil › Jira"));

        when(access.matchesSquad(eq("SQ1"), eq("intruso"), any())).thenReturn(false);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.meuTrabalho("SQ1", "intruso", "USER", TODAY)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.precisao("SQ1", "intruso", "USER", TODAY)).getStatusCode());
    }

    @Test
    @DisplayName("O membro lê com leitura de liderança só por dentro: o resultado é só dele")
    void carregaOGrupoMasDevolveSoOMeu() {
        when(cockpit.loadInputs(any(), eq("SQ1"), eq(true), any())).thenReturn(inputs(List.of(
                issue("A-1", "indeterminate", 4, 1, 3, "acc-dev", "Task"), issue("A-2", "indeterminate", 4, 1, 3, "colega", "Task")),
                List.of(membro("acc-dev", 6.0), membro("colega", 6.0)), List.of()));
        MeuTrabalho m = service.meuTrabalho("SQ1", "dev", "USER", TODAY);
        assertEquals(1, m.itens().size());
        assertEquals("A-1", m.itens().get(0).chave());
    }

    // ------------------------------------------------------------ Estamos estimando bem?

    @Test
    @DisplayName("Razão lançado/estimado só dos concluídos com estimativa E horas; separa os que ficaram de fora")
    void precisaoBasica() {
        List<SquadIssueSnapshot> is = new ArrayList<>();
        is.add(issue("D-1", "done", 10, 10, null, "a", "Story"));   // 100% no alvo
        is.add(issue("D-2", "done", 10, 15, null, "b", "Story"));   // 150% acima
        is.add(issue("D-3", "done", 10, 5, null, "c", "Task"));     // 50% abaixo
        is.add(issue("D-4", "done", 10, 11, null, "d", "Task"));    // 110% no alvo
        is.add(issue("D-5", "done", 10, 9, null, "e", "Bug"));      // 90% no alvo
        is.add(issue("D-6", "done", 10, null, null, "f", "Task"));  // sem horas
        is.add(issue("D-7", "done", null, 3, null, "g", "Task"));   // sem estimativa
        is.add(issue("O-1", "indeterminate", 10, 20, 5, "h", "Task")); // aberto: não entra
        Precisao p = SquadMetricasPessoaisService.computePrecisao(inputs(is, List.of(), List.of()));
        assertEquals(7, p.concluidos());
        assertEquals(5, p.considerados());
        assertEquals(1, p.semHorasLancadas());
        assertEquals(1, p.semEstimativa());
        assertEquals(50.0, p.estimadoHoras());
        assertEquals(50.0, p.lancadoHoras());
        assertEquals(100.0, p.razaoPercentual());
        assertEquals(3, p.noAlvo());
        assertEquals(1, p.acima());
        assertEquals(1, p.abaixo());
        assertTrue(p.amostraSuficiente());
        assertTrue(p.leitura().contains("perto do real"), p.leitura());
        assertEquals(List.of("D-2", "D-3"), p.maioresDesvios().stream().map(SquadMetricasPessoaisService.Desvio::chave).toList(),
                "só quem saiu da faixa, o de maior diferença em horas primeiro");
        var story = p.porTipo().stream().filter(t -> t.tipo().equals("Story")).findFirst().orElseThrow();
        assertEquals(2, story.itens());
        assertEquals(125.0, story.razaoPercentual());
    }

    @Test
    @DisplayName("Amostra pequena não conclui; squad que estima a menos ou a mais é dita com clareza")
    void leiturasDePrecisao() {
        Precisao pouco = SquadMetricasPessoaisService.computePrecisao(inputs(List.of(issue("D-1", "done", 10, 20, null, "a", "Task")), List.of(), List.of()));
        assertFalse(pouco.amostraSuficiente());
        assertTrue(pouco.leitura().startsWith("Só 1 item concluído tem"), pouco.leitura());

        List<SquadIssueSnapshot> menos = new ArrayList<>();
        for (int i = 0; i < 5; i++) menos.add(issue("M-" + i, "done", 10, 16, null, "a", "Task"));
        assertTrue(SquadMetricasPessoaisService.computePrecisao(inputs(menos, List.of(), List.of())).leitura().contains("estimar a menos"));

        List<SquadIssueSnapshot> mais = new ArrayList<>();
        for (int i = 0; i < 5; i++) mais.add(issue("N-" + i, "done", 10, 5, null, "a", "Task"));
        assertTrue(SquadMetricasPessoaisService.computePrecisao(inputs(mais, List.of(), List.of())).leitura().contains("estimar a mais"));
    }

    @Test
    @DisplayName("Nada concluído, ou nenhum com os dois dados: leitura honesta, sem número inventado")
    void semBase() {
        Precisao zero = SquadMetricasPessoaisService.computePrecisao(inputs(List.of(issue("O-1", "new", 4, null, 4, "a", "Task")), List.of(), List.of()));
        assertEquals(0, zero.concluidos());
        assertNull(zero.razaoPercentual());
        assertTrue(zero.leitura().contains("Nenhum item da sprint ativa foi concluído"));

        Precisao sem = SquadMetricasPessoaisService.computePrecisao(inputs(List.of(issue("D-1", "done", null, null, null, "a", "Task")), List.of(), List.of()));
        assertEquals(0, sem.considerados());
        assertNull(sem.razaoPercentual());
        assertNull(sem.estimadoHoras());
        assertTrue(sem.leitura().contains("não dá para comparar"));
    }

    @Test
    @DisplayName("Itens de gestão não entram; o resultado nunca traz nome de pessoa")
    void gestaoESemNomes() {
        List<SquadIssueSnapshot> is = new ArrayList<>();
        is.add(issue("G-1", "done", 40, 2, null, "Maria Secreta", "Task"));
        is.get(0).setTitle("Horas de gestão");
        is.add(issue("D-1", "done", 10, 10, null, "Maria Secreta", "Task"));
        Precisao p = SquadMetricasPessoaisService.computePrecisao(inputs(is, List.of(), List.of()));
        assertEquals(1, p.concluidos());
        assertFalse(p.toString().contains("Maria Secreta"));
    }
}
