package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoManual;
import com.agilespace.backend.domain.MeuTrabalhoNota;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.MeuTrabalhoManualRepository;
import com.agilespace.backend.repository.MeuTrabalhoNotaRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("MeuTrabalhoImportService - importar observações de planilha")
class MeuTrabalhoImportServiceTest {

    final JiraService jira = mock(JiraService.class);
    final UserJiraConfigRepository cfgRepo = mock(UserJiraConfigRepository.class);
    final MeuTrabalhoNotaRepository notas = mock(MeuTrabalhoNotaRepository.class);
    final MeuTrabalhoManualRepository manuais = mock(MeuTrabalhoManualRepository.class);
    final MeuTrabalhoImportService service = new MeuTrabalhoImportService(jira, cfgRepo, notas, manuais, new ObjectMapper());

    MeuTrabalhoImportServiceTest() {
        UserJiraConfig cfg = new UserJiraConfig();
        cfg.setDomain("jira.exemplo.com");
        cfg.setToken("t");
        when(cfgRepo.findById("u")).thenReturn(Optional.of(cfg));
    }

    static String issues(String... chaves) {
        StringBuilder b = new StringBuilder("{\"total\":" + chaves.length + ",\"issues\":[");
        for (int i = 0; i < chaves.length; i++) {
            if (i > 0) b.append(',');
            b.append("{\"key\":\"").append(chaves[i]).append("\",\"fields\":{\"summary\":\"Titulo ").append(chaves[i]).append("\",\"issuetype\":{\"name\":\"Bug\"}}}");
        }
        return b.append("]}").toString();
    }

    @Test
    @DisplayName("lê números de issue: lista com números soltos, link do Jira, data no texto não vira issue")
    void chaves() {
        assertEquals(List.of("DDINTEGRA-12759", "DDINTEGRA-12761", "DDINTEGRA-12762"), MeuTrabalhoImportService.chaves("DDINTEGRA-12759 / 12761 / 12762 "));
        assertEquals(List.of("DDWMISSI-1664", "DDWMISSI-1505"), MeuTrabalhoImportService.chaves("DDWMISSI-1664 / 1505"));
        assertEquals(List.of("DVAROMNICK-2307"), MeuTrabalhoImportService.chaves("https://jiraproducao.totvs.com.br/browse/DVAROMNICK-2307"));
        assertEquals(List.of("DDPDV-1"), MeuTrabalhoImportService.chaves("ddpdv-1 encerrada 30/04"));
        assertEquals(List.of(), MeuTrabalhoImportService.chaves("Reunião de alinhamento"));
        assertEquals(List.of(), MeuTrabalhoImportService.chaves(""));
    }

    @Test
    @DisplayName("stack da planilha vira a do portal; desconhecida fica vazia")
    void stacks() {
        assertEquals("Java", MeuTrabalhoImportService.stack("API Java"));
        assertEquals("Banco", MeuTrabalhoImportService.stack("PL/SQL"));
        assertEquals("Delphi", MeuTrabalhoImportService.stack("Delphi"));
        assertEquals("WSH", MeuTrabalhoImportService.stack("WSH"));
        assertEquals("Gestão", MeuTrabalhoImportService.stack("Gestão"));
        assertEquals("", MeuTrabalhoImportService.stack("Python"));
    }

    @Test
    @DisplayName("mês por nome (com ou sem acento) ou número; data = primeiro dia do mês")
    void datas() {
        assertEquals("2025-03-01", MeuTrabalhoImportService.data("2025", "Março"));
        assertEquals("2026-12-01", MeuTrabalhoImportService.data("2026", "12"));
        assertEquals("2026-02-01", MeuTrabalhoImportService.data("2026", "fev"));
        assertEquals("", MeuTrabalhoImportService.data("", "Março"));
        assertEquals("", MeuTrabalhoImportService.data("2025", "x"));
    }

    @Test
    @DisplayName("acha as colunas pelo cabeçalho e o ano pela cara dos valores")
    void colunas() {
        List<String> cab = List.of("Column 8", "Mês", "TAREFA", "Tipo", "Tipo 2", "Status", "Observação");
        List<List<String>> dados = List.of(List.of("2025", "Janeiro", "DDWMISSI-813", "Apoio", "API Java", "Concluido"),
                List.of("2026", "Março", "DDPDV-1", "Gestão", "PL/SQL", "Concluido", "ok"));
        int[] c = MeuTrabalhoImportService.colunas(cab, dados);
        assertArrayEquals(new int[] {2, 6, 4, 0, 1}, c);
    }

    @Test
    @DisplayName("o que já está salvo vale; vazio nunca apaga; substituir troca")
    void escolher() {
        assertEquals("velha", MeuTrabalhoImportService.escolher("velha", "nova", false));
        assertEquals("nova", MeuTrabalhoImportService.escolher("velha", "nova", true));
        assertEquals("nova", MeuTrabalhoImportService.escolher("", "nova", false));
        assertEquals("velha", MeuTrabalhoImportService.escolher("velha", "", true));
    }

    @Test
    @DisplayName("Jira recusa o lote por chave inexistente: tira a chave citada e tenta de novo")
    void loteComChaveInexistente() {
        when(jira.searchIssues(any())).thenAnswer(inv -> {
            JiraSearchRequest r = inv.getArgument(0);
            if (r.getJql().contains("XX-9")) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("{\"errorMessages\":[\"An issue with key 'XX-9' does not exist for field 'key'.\"]}");
            }
            return ResponseEntity.ok(issues("VD-1", "VD-2"));
        });
        UserJiraConfig cfg = cfgRepo.findById("u").orElseThrow();
        var r = service.existentes(cfg, new ArrayList<>(List.of("VD-1", "XX-9", "VD-2")));
        assertEquals(2, r.size());
        assertEquals("Titulo VD-1", r.get("VD-1").titulo());
        assertNull(r.get("XX-9"));
        verify(jira, times(2)).searchIssues(any());
    }

    @Test
    @DisplayName("conferir: separa achadas e não achadas, junta linhas da mesma issue e mostra o que já está salvo")
    void conferir() {
        when(jira.searchIssues(any())).thenAnswer(inv -> {
            JiraSearchRequest r = inv.getArgument(0);
            if (r.getJql().contains("ZZ-1")) return ResponseEntity.status(400).body("{\"errorMessages\":[\"The value 'ZZ-1' does not exist for the field 'key'.\"]}");
            return ResponseEntity.ok(issues("VD-1", "VD-2"));
        });
        when(notas.findByUserIdAndIssueKeyIn(eq("u"), anyCollection())).thenReturn(List.of(
                MeuTrabalhoNota.builder().userId("u").issueKey("VD-1").observacao("já escrita").build()));
        String csv = "Ano;Mês;TAREFA;Tipo 2;Observação\n"
                + "2025;Janeiro;VD-1;API Java;primeira\n"
                + "2025;Fevereiro;VD-1;API Java;segunda\n"
                + "2025;Março;VD-2 / ZZ-1;PL/SQL;\n"
                + "2025;Abril;;Delphi;reunião com cliente\n"
                + "2025;Maio;VD-3;;\n"
                + "2025;Maio;VD-4;Python;\n";
        var c = service.conferir("u", "p.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertEquals("TAREFA", c.colunas().chave());
        assertEquals(2, c.achadas().size());
        var vd1 = c.achadas().stream().filter(a -> a.chave().equals("VD-1")).findFirst().orElseThrow();
        assertEquals("primeira · segunda", vd1.observacao());
        assertEquals("Java", vd1.stack());
        assertEquals("já escrita", vd1.observacaoAtual());
        assertEquals(List.of(2, 3), vd1.linhas());
        assertEquals(2, c.naoAchadas().size(), "ZZ-1 e a linha sem número");
        var semNumero = c.naoAchadas().stream().filter(n -> n.chave().isEmpty()).findFirst().orElseThrow();
        assertEquals("2025-04-01", semNumero.data());
        assertEquals("reunião com cliente", semNumero.observacao());
        assertEquals(2, c.linhasSemDados(), "VD-3 sem nada e VD-4 com stack desconhecida");
        assertEquals(List.of("Python"), c.stacksNaoReconhecidas());
        assertFalse(c.jiraIndisponivel());
    }

    @Test
    @DisplayName("aplicar: cria, completa sem apagar, mantém o que já tinha e cria trabalho fora do Jira em sequência")
    void aplicar() {
        MeuTrabalhoNota existente = MeuTrabalhoNota.builder().userId("u").issueKey("VD-1").observacao("minha").build();
        when(notas.findByUserIdAndIssueKeyIn(eq("u"), anyCollection())).thenReturn(List.of(existente));
        when(manuais.maxNumero("u")).thenReturn(4);
        var req = new MeuTrabalhoImportService.AplicarRequest(List.of(
                new MeuTrabalhoImportService.ItemAplicar("vd-1", "Java", "da planilha"),
                new MeuTrabalhoImportService.ItemAplicar("VD-2", "", "nova")),
                List.of(new MeuTrabalhoImportService.ManualAplicar("Reunião com cliente", "2025-04-01", "Delphi", "obs")), false);
        var r = service.aplicar("u", req);
        assertEquals(1, r.notasNovas());
        assertEquals(1, r.notasAtualizadas(), "VD-1 ganhou a stack, a observação dela ficou");
        assertEquals(1, r.manuaisCriados());
        assertEquals("minha", existente.getObservacao());
        assertEquals("Java", existente.getStack());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MeuTrabalhoManual>> cap = ArgumentCaptor.forClass(List.class);
        verify(manuais).saveAll(cap.capture());
        assertEquals("MEU-5", cap.getValue().get(0).chave());
        assertEquals(0, cap.getValue().get(0).getHoras().signum());
    }

    @Test
    @DisplayName("aplicar recusa chave MEU- (fora do Jira) e stack desconhecida")
    void aplicarRecusa() {
        assertThrows(Exception.class, () -> service.aplicar("u", new MeuTrabalhoImportService.AplicarRequest(
                List.of(new MeuTrabalhoImportService.ItemAplicar("MEU-1", "", "x")), List.of(), false)));
        assertThrows(Exception.class, () -> service.aplicar("u", new MeuTrabalhoImportService.AplicarRequest(
                List.of(new MeuTrabalhoImportService.ItemAplicar("VD-1", "Cobol", "x")), List.of(), false)));
    }
}
