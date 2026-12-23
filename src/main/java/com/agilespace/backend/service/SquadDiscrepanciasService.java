package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaNotificacao;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.DiscrepanciaNotificacaoRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.agilespace.backend.service.SquadCockpitService.Aging;
import com.agilespace.backend.service.SquadCockpitService.Inputs;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Discrepâncias dos dados do Jira na sprint ativa (só liderança) e a ação "notificar no Jira": um comentário na issue
 * marcando o responsável. A detecção é pura ({@link #detectar}); a notificação sempre tem prévia e só escreve com
 * {@code confirmar=true}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadDiscrepanciasService {

    public static final String SEM_ESTIMATIVA = "SEM_ESTIMATIVA";
    public static final String PARADO_ALEM_DO_NORMAL = "PARADO_ALEM_DO_NORMAL";
    public static final String ATRASADO_PARA_INICIAR = "ATRASADO_PARA_INICIAR";
    public static final String SEM_RESPONSAVEL = "SEM_RESPONSAVEL";
    public static final String HORAS_ACIMA_DO_ESTIMADO = "HORAS_ACIMA_DO_ESTIMADO";

    static final List<String> TIPOS = List.of(SEM_ESTIMATIVA, PARADO_ALEM_DO_NORMAL, ATRASADO_PARA_INICIAR,
            SEM_RESPONSAVEL, HORAS_ACIMA_DO_ESTIMADO);

    public static final int MAX_CHAVES = 25;
    static final long PULAR_ATE_HORAS = 24;
    static final long HISTORICO_DIAS = 7;
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    private final SquadService squadService;
    private final SquadCockpitService cockpitService;
    private final SquadAccessService accessService;
    private final JiraService jiraService;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final DiscrepanciaNotificacaoRepository notificacaoRepository;

    // ---------------------------------------------------------------- respostas

    public record Resumo(String tipo, String titulo, int quantidade, String descricao) {}

    public record Item(String chave, String titulo, String tipo, String status, String responsavelId, String responsavelNome,
                       String detalhe, Integer diasParado, Double estimativaHoras, Double lancadoHoras, String jaNotificadoEm) {}

    public record Resultado(String sprintId, String sprintNome, String geradoEm, List<Resumo> resumo, List<Item> itens) {}

    public record NotificarRequest(List<String> chaves, String tipo, Boolean confirmar) {}

    public record Previa(String chave, String responsavelNome, String texto, String jaNotificadoEm, boolean seraPulada, String motivo) {}

    public record Notificacao(String chave, String resultado, String mensagem) {}

    public record NotificarResposta(boolean confirmado, List<Previa> previa, List<Notificacao> resultados) {}

    // ---------------------------------------------------------------- listar

    public Resultado listar(String squadId, String userId, String role, String tipo, String responsavel, String status) {
        return listar(squadId, userId, role, tipo, responsavel, status, LocalDate.now(ZONE));
    }

    Resultado listar(String squadId, String userId, String role, String tipo, String responsavel, String status, LocalDate today) {
        requireLeadership(squadId, userId, role);
        Squad squad = squadService.getSquad(squadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
        String tipoNorm = tipo == null || tipo.isBlank() ? null : tipo.trim().toUpperCase(Locale.ROOT);
        if (tipoNorm != null && !TIPOS.contains(tipoNorm)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tipo de discrepância desconhecido: " + tipo);
        }
        Inputs in = cockpitService.loadInputs(squad, squadId, true, today);
        List<Item> todos = detectar(in);
        return montar(in, todos, tipoNorm, responsavel, status);
    }

    /**
     * Resumo para o aviso automático (sem usuário logado: quem chama já decidiu que a squad pode ser avisada). Mesmas
     * regras de {@link #listar}, sem filtros; lê só o banco.
     */
    public Resultado resumoParaAviso(Squad squad, LocalDate today) {
        Inputs in = cockpitService.loadInputs(squad, squad.getId(), true, today);
        return montar(in, detectar(in), null, null, null);
    }

    /** Aplica filtros combináveis (resumo conta só pelos filtros de pessoa e status, para as abas não sumirem). */
    Resultado montar(Inputs in, List<Item> todos, String tipo, String responsavel, String status) {
        Map<String, LocalDateTime> ultimas = ultimasNotificacoes(in.squadId(), todos);
        List<Item> base = new ArrayList<>();
        for (Item i : todos) {
            if (!igual(responsavel, i.responsavelId(), i.responsavelNome())) continue;
            if (status != null && !status.isBlank() && !status.trim().equalsIgnoreCase(i.status())) continue;
            LocalDateTime when = ultimas.get(i.chave() + "|" + i.tipo());
            base.add(when == null ? i : new Item(i.chave(), i.titulo(), i.tipo(), i.status(), i.responsavelId(), i.responsavelNome(),
                    i.detalhe(), i.diasParado(), i.estimativaHoras(), i.lancadoHoras(), when.atZone(ZoneId.systemDefault()).toInstant().toString()));
        }
        Aging aging = SquadCockpitService.aging(in);
        List<Resumo> resumo = new ArrayList<>();
        List<Item> itens = new ArrayList<>();
        for (String t : TIPOS) {
            int n = 0;
            for (Item i : base) {
                if (!t.equals(i.tipo())) continue;
                n++;
                if (tipo == null || tipo.equals(t)) itens.add(i);
            }
            resumo.add(new Resumo(t, titulo(t), n, descricao(t, aging)));
        }
        return new Resultado(in.sprintId(), in.sprintNome(), Instant.now().toString(), resumo, itens);
    }

    private static boolean igual(String filtro, String id, String nome) {
        if (filtro == null || filtro.isBlank()) return true;
        String f = filtro.trim();
        return f.equalsIgnoreCase(id) || f.equalsIgnoreCase(nome);
    }

    // ---------------------------------------------------------------- detecção (pura)

    static String titulo(String tipo) {
        return switch (tipo) {
            case SEM_ESTIMATIVA -> "Sem estimativa";
            case PARADO_ALEM_DO_NORMAL -> "Parado além do normal";
            case ATRASADO_PARA_INICIAR -> "Atrasado para iniciar";
            case SEM_RESPONSAVEL -> "Sem responsável";
            case HORAS_ACIMA_DO_ESTIMADO -> "Horas acima do estimado";
            default -> tipo;
        };
    }

    static String descricao(String tipo, Aging aging) {
        String n = aging == null || aging.sleDays() == null ? "o limite da squad (ainda sem histórico suficiente para calcular)"
                : fmt(aging.sleDays()) + " dias úteis, o limite da squad";
        return switch (tipo) {
            case SEM_ESTIMATIVA -> "Itens da sprint ativa, ainda não concluídos, sem estimativa de horas. Sem estimativa a previsão e a capacidade da sprint ficam erradas.";
            case PARADO_ALEM_DO_NORMAL -> "Itens em andamento há mais tempo do que a squad costuma levar (" + n + "). Podem estar travados sem ninguém ter percebido.";
            case ATRASADO_PARA_INICIAR -> "Itens ainda em \"a fazer\" depois da data prevista de início. Quando a tarefa não tem data de início no Jira, vale \"a fazer há mais de N dias úteis desde o início da sprint\", com N = " + n + ".";
            case SEM_RESPONSAVEL -> "Itens em andamento sem responsável no Jira. Ninguém é cobrado por eles e as horas não aparecem na carga de ninguém.";
            case HORAS_ACIMA_DO_ESTIMADO -> "Itens em que as horas lançadas já passaram do estimado. A estimativa pode estar baixa ou o trabalho cresceu.";
            default -> "";
        };
    }

    /**
     * Itens de gestão (reserva de horas, cerimônia, apoio): por natureza não têm estimativa nem responsável de entrega,
     * então avisar deles só gera ruído. Comparação sem acento e sem diferenciar maiúsculas, em qualquer parte do título.
     */
    static final List<String> TITULOS_DE_GESTAO = List.of("horas de gestao", "refinamento", "apoio - diversos");

    static boolean itemDeGestao(String titulo) {
        if (titulo == null) return false;
        String t = java.text.Normalizer.normalize(titulo.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        for (String padrao : TITULOS_DE_GESTAO) if (t.contains(padrao)) return true;
        return false;
    }

    /** Todas as discrepâncias da sprint ativa; concluídos e itens de gestão nunca entram. Um item pode aparecer em mais de um tipo. */
    static List<Item> detectar(Inputs in) {
        Aging aging = SquadCockpitService.aging(in);
        Map<String, SquadIssueSnapshot> overByKey = new HashMap<>();
        for (SquadIssueSnapshot s : aging.over()) overByKey.put(s.getJiraKey(), s);
        List<Item> out = new ArrayList<>();
        for (SquadIssueSnapshot s : in.issues()) {
            if ("done".equals(s.getStatusCategory())) continue;
            if (itemDeGestao(s.getTitle())) continue;
            boolean emAndamento = "indeterminate".equals(s.getStatusCategory());
            Double est = horas(s.getEstimateSec());
            Double lan = horas(s.getLoggedSec());

            if (s.getEstimateSec() == null || s.getEstimateSec() <= 0) {
                out.add(item(s, SEM_ESTIMATIVA, "Sem estimativa de horas", null, est, lan));
            }
            if (overByKey.containsKey(s.getJiraKey())) {
                int dias = aging.ageByKey().getOrDefault(s.getJiraKey(), 0);
                out.add(item(s, PARADO_ALEM_DO_NORMAL, "Em andamento há " + dias + " dias úteis (limite da squad: " + fmt(aging.sleDays()) + ")", dias, est, lan));
            }
            if ("new".equals(s.getStatusCategory())) {
                Integer atraso = diasAtraso(in, s, aging);
                if (atraso != null) {
                    boolean porData = temDataReal(s);
                    out.add(item(s, ATRASADO_PARA_INICIAR, porData
                            ? "A fazer há " + atraso + " dias úteis depois da data prevista de início (" + s.getTargetStart().substring(0, 10) + ")"
                            : "A fazer há " + atraso + " dias úteis desde o início da sprint (limite da squad: " + fmt(aging.sleDays()) + ")", atraso, est, lan));
                }
            }
            if (emAndamento && (s.getAssigneeId() == null || s.getAssigneeId().isBlank())) {
                out.add(item(s, SEM_RESPONSAVEL, "Em andamento e sem responsável", null, est, lan));
            }
            if (s.getEstimateSec() != null && s.getEstimateSec() > 0 && s.getLoggedSec() != null && s.getLoggedSec() > s.getEstimateSec()) {
                out.add(item(s, HORAS_ACIMA_DO_ESTIMADO, "Lançado " + fmt(lan) + " h de " + fmt(est) + " h estimadas", null, est, lan));
            }
        }
        return out;
    }

    private static boolean temDataReal(SquadIssueSnapshot s) {
        return s.getTargetStart() != null && s.getTargetStart().length() >= 10
                && !Boolean.TRUE.equals(s.getDatesAreInferred()) && parse(s.getTargetStart()) != null;
    }

    /** Dias úteis de atraso para iniciar, ou null se não está atrasado (ou sem base para dizer). */
    private static Integer diasAtraso(Inputs in, SquadIssueSnapshot s, Aging aging) {
        LocalDate base;
        if (temDataReal(s)) {
            base = parse(s.getTargetStart());
            if (!base.isBefore(in.today())) return null;
            int d = SquadCockpitService.workingDaysSince(in, base.atStartOfDay(ZONE).toInstant());
            return d > 0 ? d : null;
        }
        if (aging.sleDays() == null || in.sprintStart() == null) return null;
        int d = SquadCockpitService.workingDaysSince(in, in.sprintStart().atStartOfDay(ZONE).toInstant());
        return d > aging.sleDays() ? d : null;
    }

    private static LocalDate parse(String s) {
        try {
            return LocalDate.parse(s.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Item item(SquadIssueSnapshot s, String tipo, String detalhe, Integer dias, Double est, Double lan) {
        String id = s.getAssigneeId() == null || s.getAssigneeId().isBlank() ? null : s.getAssigneeId();
        String nome = s.getAssigneeName() == null || s.getAssigneeName().isBlank() ? null : s.getAssigneeName();
        return new Item(s.getJiraKey(), s.getTitle() != null ? s.getTitle() : s.getJiraKey(), tipo, s.getStatus(), id, nome,
                detalhe, dias, est, lan, null);
    }

    private static Double horas(Long sec) {
        return sec == null ? null : Math.round(sec / 360.0) / 10.0;
    }

    private static String fmt(Double v) {
        if (v == null) return "?";
        return v == Math.floor(v) ? String.valueOf(v.longValue()) : String.valueOf(v).replace('.', ',');
    }

    // ---------------------------------------------------------------- notificar

    public NotificarResposta notificar(String squadId, String userId, String role, NotificarRequest req) {
        requireLeadership(squadId, userId, role);
        if (req == null || req.chaves() == null || req.chaves().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe ao menos uma tarefa.");
        }
        LinkedHashSet<String> chaves = new LinkedHashSet<>();
        for (String c : req.chaves()) if (c != null && !c.isBlank()) chaves.add(c.trim());
        if (chaves.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe ao menos uma tarefa.");
        if (chaves.size() > MAX_CHAVES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No máximo " + MAX_CHAVES + " tarefas por vez.");
        }
        String tipo = req.tipo() == null ? "" : req.tipo().trim().toUpperCase(Locale.ROOT);
        if (!TIPOS.contains(tipo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tipo de discrepância desconhecido: " + req.tipo());
        }
        boolean confirmar = Boolean.TRUE.equals(req.confirmar());
        Squad squad = squadService.getSquad(squadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));

        LocalDate today = LocalDate.now(ZONE);
        Inputs in = cockpitService.loadInputs(squad, squadId, true, today);
        Aging aging = SquadCockpitService.aging(in);
        Map<String, Item> atuais = new HashMap<>();
        for (Item i : detectar(in)) if (tipo.equals(i.tipo())) atuais.put(i.chave(), i);
        Map<String, SquadIssueSnapshot> snaps = new HashMap<>();
        for (SquadIssueSnapshot s : in.issues()) snaps.put(s.getJiraKey(), s);
        Map<String, DiscrepanciaNotificacao> recentes = notificacoesRecentes(squadId, chaves, tipo);

        Creds creds = confirmar ? requireCreds(userId, squad) : null;
        boolean cloud = creds != null ? isCloud(creds.domain()) : isCloud(domainOf(userId, squad));

        List<Previa> previas = new ArrayList<>();
        List<Notificacao> resultados = new ArrayList<>();
        for (String chave : chaves) {
            Item item = atuais.get(chave);
            SquadIssueSnapshot snap = snaps.get(chave);
            String texto = item == null || snap == null ? null : texto(tipo, item, snap, in, aging, cloud);
            DiscrepanciaNotificacao ultima = recentes.get(chave);
            String jaEm = ultima == null ? null : ultima.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant().toString();
            String motivo = null;
            if (item == null) {
                motivo = "Esta tarefa não tem mais essa discrepância na sprint ativa.";
            } else if (ultima != null && ultima.getCreatedAt().isAfter(LocalDateTime.now().minusHours(PULAR_ATE_HORAS))) {
                motivo = "Já notificada há menos de " + PULAR_ATE_HORAS + " horas.";
            }
            previas.add(new Previa(chave, item == null ? null : item.responsavelNome(), texto, jaEm, motivo != null, motivo));
            if (!confirmar) continue;

            if (motivo != null) {
                resultados.add(new Notificacao(chave, "PULADA", motivo));
                continue;
            }
            try {
                List<JsonNode> existentes = jiraService.listComments(creds.domain(), creds.token(), chave);
                if (JiraPublishService.findExistingComment(existentes, texto) != null) {
                    resultados.add(new Notificacao(chave, "PULADA", "O mesmo comentário já está nesta tarefa no Jira."));
                    continue;
                }
                String commentId = jiraService.addComment(creds.domain(), creds.token(), chave, texto);
                registrar(squadId, chave, tipo, texto, commentId, userId);
                resultados.add(new Notificacao(chave, "NOTIFICADA", "Comentário publicado no Jira."));
            } catch (JiraService.JiraWriteException e) {
                resultados.add(new Notificacao(chave, "ERRO", erroJira(e)));
            } catch (RuntimeException e) {
                log.warn("Falha ao notificar {} no Jira: {}", chave, e.getMessage());
                resultados.add(new Notificacao(chave, "ERRO", "Não foi possível comentar no Jira: " + e.getMessage()));
            }
        }
        return new NotificarResposta(confirmar, previas, confirmar ? resultados : List.of());
    }

    private static String erroJira(JiraService.JiraWriteException e) {
        if (e.getStatus() == 401 || e.getStatus() == 403) {
            return "O Jira recusou seu token ou você não tem permissão para comentar nesta tarefa. Confira o token no seu perfil.";
        }
        if (e.getStatus() == 404) return "Tarefa não encontrada no Jira.";
        return e.getMessage();
    }

    private void registrar(String squadId, String chave, String tipo, String texto, String commentId, String userId) {
        try {
            notificacaoRepository.save(DiscrepanciaNotificacao.builder().id(UUID.randomUUID().toString()).squadId(squadId)
                    .jiraKey(chave).tipo(tipo).texto(texto).commentId(commentId).solicitante(userId)
                    .createdAt(LocalDateTime.now()).build());
        } catch (RuntimeException e) {
            // O comentário já está no Jira: falhar o registro não pode virar "erro" nem fazer repetir o envio na tela.
            log.error("Comentário de discrepância postado em {} mas o registro falhou: {}", chave, e.getMessage());
        }
    }

    private Map<String, DiscrepanciaNotificacao> notificacoesRecentes(String squadId, java.util.Collection<String> chaves, String tipo) {
        Map<String, DiscrepanciaNotificacao> out = new HashMap<>();
        List<DiscrepanciaNotificacao> lista = notificacaoRepository.findBySquadIdAndJiraKeyInAndCreatedAtAfter(
                squadId, chaves, LocalDateTime.now().minusDays(HISTORICO_DIAS));
        if (lista == null) return out;
        for (DiscrepanciaNotificacao n : lista) {
            if (!tipo.equals(n.getTipo())) continue;
            out.merge(n.getJiraKey(), n, (a, b) -> a.getCreatedAt().isAfter(b.getCreatedAt()) ? a : b);
        }
        return out;
    }

    private Map<String, LocalDateTime> ultimasNotificacoes(String squadId, List<Item> itens) {
        Map<String, LocalDateTime> out = new HashMap<>();
        if (itens.isEmpty()) return out;
        LinkedHashSet<String> chaves = new LinkedHashSet<>();
        for (Item i : itens) chaves.add(i.chave());
        List<DiscrepanciaNotificacao> lista = notificacaoRepository.findBySquadIdAndJiraKeyInAndCreatedAtAfter(
                squadId, chaves, LocalDateTime.now().minusDays(HISTORICO_DIAS));
        if (lista == null) return out;
        for (DiscrepanciaNotificacao n : lista) {
            out.merge(n.getJiraKey() + "|" + n.getTipo(), n.getCreatedAt(), (a, b) -> a.isAfter(b) ? a : b);
        }
        return out;
    }

    // ---------------------------------------------------------------- texto do comentário

    static String texto(String tipo, Item item, SquadIssueSnapshot snap, Inputs in, Aging aging, boolean cloud) {
        String mencao = mencao(snap, cloud);
        String saudacao = mencao != null ? "Olá, " + mencao + "!" : item.responsavelNome() != null ? "Olá, " + item.responsavelNome() + "!" : "Olá!";
        String sprint = in.sprintNome() != null ? " da sprint " + in.sprintNome() : " da sprint atual";
        String corpo = switch (tipo) {
            case SEM_ESTIMATIVA -> "Esta tarefa" + sprint + " está sem estimativa de horas. Pode preencher a estimativa original? Sem ela a previsão e a capacidade da sprint ficam imprecisas.";
            case PARADO_ALEM_DO_NORMAL -> "Esta tarefa está em andamento há mais tempo do que o normal para a squad (" + item.detalhe() + "). Está tudo bem com ela? Se houver impedimento, marque no Jira ou avise a liderança; se já terminou, atualize o status.";
            case ATRASADO_PARA_INICIAR -> "Esta tarefa" + sprint + " ainda está em \"a fazer\" (" + item.detalhe() + "). Pode iniciá-la ou nos dizer se a data precisa mudar?";
            case SEM_RESPONSAVEL -> "Esta tarefa está em andamento, mas sem responsável no Jira. Quem está trabalhando nela? Por favor, atribua a tarefa a alguém.";
            case HORAS_ACIMA_DO_ESTIMADO -> "As horas lançadas nesta tarefa já passaram do estimado (" + item.detalhe() + "). Pode revisar a estimativa ou nos contar se o trabalho cresceu?";
            default -> "";
        };
        return saudacao + " " + corpo + " Obrigado!\n\n(Aviso enviado pela liderança da squad pelo Portal Tech V&D.)";
    }

    /** Menção só quando dá para marcar de verdade: Cloud usa accountId; Server/DC não tem como a partir da chave interna. */
    static String mencao(SquadIssueSnapshot snap, boolean cloud) {
        String id = snap.getAssigneeId();
        if (id == null || id.isBlank() || PersonIdentity.isSyntheticId(id)) return null;
        if (cloud) return "[~accountid:" + id.trim() + "]";
        if (PersonIdentity.isJiraServerKey(id)) return null;
        return "[~" + id.trim() + "]";
    }

    // ---------------------------------------------------------------- credenciais e acesso

    record Creds(String domain, String token) {}

    private Creds requireCreds(String userId, Squad squad) {
        UserJiraConfig cfg = userId == null ? null : userJiraConfigRepository.findById(userId).orElse(null);
        if (cfg == null || cfg.getToken() == null || cfg.getToken().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configure seu token do Jira no perfil antes de notificar.");
        }
        String domain = cfg.getDomain();
        if (domain == null || domain.isBlank()) domain = squad.getJiraDomain();
        if (domain == null || domain.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nenhum domínio do Jira configurado.");
        }
        return new Creds(domain.trim(), cfg.getToken());
    }

    private String domainOf(String userId, Squad squad) {
        UserJiraConfig cfg = userId == null ? null : userJiraConfigRepository.findById(userId).orElse(null);
        if (cfg != null && cfg.getDomain() != null && !cfg.getDomain().isBlank()) return cfg.getDomain();
        return squad.getJiraDomain();
    }

    private static boolean isCloud(String domain) {
        return domain != null && domain.toLowerCase(Locale.ROOT).contains("atlassian.net");
    }

    private void requireLeadership(String squadId, String userId, String role) {
        if (!accessService.isSquadLeadership(squadId, userId, role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Apenas a liderança da squad vê e notifica discrepâncias.");
        }
    }
}
