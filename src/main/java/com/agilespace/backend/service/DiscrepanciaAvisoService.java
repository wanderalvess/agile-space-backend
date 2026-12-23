package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoConfig;
import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.DiscrepanciaAvisoPessoal;
import com.agilespace.backend.repository.DiscrepanciaAvisoConfigRepository;
import com.agilespace.backend.repository.DiscrepanciaAvisoPessoalRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Aviso automático das discrepâncias da sprint: a liderança de cada squad define frequência, dias, hora, tipos e canais
 * (Google Chat da squad e/ou sino da liderança). O envio roda no {@code DiscrepanciaAvisoScheduler}.
 *
 * <p>Privacidade: a mensagem do Chat só leva contagem por tipo e, por tipo, até {@value #MAX_ITENS_POR_TIPO} itens com chave e
 * título. Nunca nomes de pessoas nem horas lançadas. Não envia mensagem vazia.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DiscrepanciaAvisoService {

    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String LINK = "/squad/metricas?pergunta=discrepancias";

    /** Link da tela de discrepâncias já na squad certa (o sino e o Chat nunca dependem da squad ativa da sessão). */
    static String link(String squadId) {
        if (squadId == null || squadId.isBlank()) return LINK;
        return LINK + "&squadId=" + java.net.URLEncoder.encode(squadId, java.nio.charset.StandardCharsets.UTF_8);
    }
    static final int MAX_ITENS_POR_TIPO = 5;
    static final int MAX_TITULO = 100;
    static final LocalTime HORA_MIN = LocalTime.of(6, 0);
    static final LocalTime HORA_MAX = LocalTime.of(20, 0);
    static final String MSG_SEM_WEBHOOK = "Cadastre o espaço do Google Chat da squad antes de ligar o aviso no Chat.";
    static final List<String> TIPOS = SquadDiscrepanciasService.TIPOS;
    static final List<Integer> DIAS_UTEIS = List.of(1, 2, 3, 4, 5);

    private final DiscrepanciaAvisoConfigRepository repository;
    private final DiscrepanciaAvisoPessoalRepository pessoalRepository;
    private final SquadAccessService accessService;
    private final SquadService squadService;
    private final SquadDiscrepanciasService discrepanciasService;
    private final SquadChatService chatService;
    private final NotificationService notificationService;
    private final SquadHoursService squadHoursService;

    /** Endereço do portal para o link na mensagem. Vazio = mensagem sem link. */
    @Value("${app.public-url:}")
    private String publicUrl;

    // ---------------------------------------------------------------- contrato

    public record Aviso(boolean ativo, String frequencia, List<Integer> diasSemana, String hora, List<String> tipos,
                        boolean canalChat, boolean canalSino, boolean chatConfigurado, String ultimoEnvioEm,
                        String proximoEnvioEm) {}

    public record AvisoRequest(Boolean ativo, String frequencia, List<Integer> diasSemana, String hora, List<String> tipos,
                               Boolean canalChat, Boolean canalSino) {}

    public record TesteResposta(String resultado, String mensagem) {}

    // ---------------------------------------------------------------- endpoints

    public Aviso get(String squadId, String userId, String role) {
        requireLeadership(squadId, userId, role);
        return toAviso(squadId, repository.findById(squadId).orElseGet(() -> padrao(squadId)), ZonedDateTime.now(ZONE));
    }

    public Aviso salvar(String squadId, String userId, String role, AvisoRequest req) {
        return salvar(squadId, userId, role, req, ZonedDateTime.now(ZONE));
    }

    Aviso salvar(String squadId, String userId, String role, AvisoRequest req, ZonedDateTime now) {
        requireLeadership(squadId, userId, role);
        if (req == null) throw bad("Informe a configuração do aviso.");
        DiscrepanciaAvisoConfig cfg = repository.findById(squadId).orElseGet(() -> padrao(squadId));

        boolean ativo = req.ativo() != null ? req.ativo() : cfg.isAtivo();
        boolean chat = req.canalChat() != null ? req.canalChat() : cfg.isCanalChat();
        boolean sino = req.canalSino() != null ? req.canalSino() : cfg.isCanalSino();

        String freq = req.frequencia() == null ? cfg.getFrequencia() : req.frequencia().trim().toUpperCase();
        if (!freq.equals("DIARIA") && !freq.equals("SEMANAL")) throw bad("Frequência inválida: use DIARIA ou SEMANAL.");

        List<Integer> dias = parseDias(cfg.getDiasSemana());
        if (freq.equals("SEMANAL")) {
            if (req.diasSemana() != null) dias = validarDias(req.diasSemana());
            if (dias.isEmpty()) throw bad("Escolha ao menos um dia da semana (segunda a sexta).");
        } // DIARIA: dias ignorados, vale todo dia útil

        String hora = req.hora() == null ? cfg.getHora() : validarHora(req.hora());

        List<String> tipos = req.tipos() == null ? parseTipos(cfg.getTipos()) : validarTipos(req.tipos());

        if (ativo && !chat && !sino) throw bad("Ligue ao menos um canal (Google Chat ou sino) para ativar o aviso.");
        if (ativo && chat && !chatService.status(squadId).configured()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, MSG_SEM_WEBHOOK);
        }

        cfg.setAtivo(ativo);
        cfg.setFrequencia(freq);
        cfg.setDiasSemana(joinInts(dias));
        cfg.setHora(hora);
        cfg.setTipos(String.join(",", tipos));
        cfg.setCanalChat(chat);
        cfg.setCanalSino(sino);
        cfg.setConfiguradoPor(userId);
        cfg.setConfiguradoEm(now.toLocalDateTime());
        // Ligou (ou mudou) depois do horário de hoje: começa na próxima janela, sem disparar de imediato.
        if (ativo && isDiaAgendado(cfg, now.toLocalDate()) && !now.toLocalTime().isBefore(LocalTime.parse(hora))) {
            cfg.setUltimoDiaProcessado(now.toLocalDate());
        }
        repository.save(cfg);
        return toAviso(squadId, cfg, now);
    }

    public TesteResposta testar(String squadId, String userId, String role) {
        requireLeadership(squadId, userId, role);
        Squad squad = squadService.getSquad(squadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
        DiscrepanciaAvisoConfig cfg = repository.findById(squadId).orElseGet(() -> padrao(squadId));
        SquadDiscrepanciasService.Resultado r = discrepanciasService.resumoParaAviso(squad, LocalDate.now(ZONE));
        String texto = "*TESTE — aviso de discrepâncias da sprint*\n"
                + "Esta é uma mensagem de teste enviada pela liderança; o aviso de verdade segue a frequência configurada.\n"
                + composeChatBody(squad, r, parseTipos(cfg.getTipos()), publicUrl);
        SquadChatService.Delivery d = chatService.postNow(squadId, texto);
        return switch (d) {
            case SENT -> new TesteResposta("ENVIADO", "Mensagem de teste enviada ao Google Chat da squad.");
            case NOT_CONFIGURED -> new TesteResposta("SEM_CHAT", MSG_SEM_WEBHOOK);
            case FAILED -> new TesteResposta("FALHOU", "Não foi possível enviar ao Google Chat. Confira o espaço cadastrado e tente de novo.");
        };
    }

    // ---------------------------------------------------------------- agendador

    /** Avalia todas as squads com o aviso ligado. Falha em uma não derruba as outras. Devolve quantas squads processou. */
    public int rodar(ZonedDateTime now) {
        int n = 0;
        for (DiscrepanciaAvisoConfig cfg : repository.findByAtivoTrue()) {
            if (!isDevido(cfg, now)) continue;
            try {
                processar(cfg, now);
                n++;
            } catch (Exception e) {
                log.error("[discrepancias-aviso] squad {}: falhou: {}", cfg.getSquadId(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    /** Hoje é dia de envio, o horário já passou e esta janela ainda não foi processada. */
    static boolean isDevido(DiscrepanciaAvisoConfig cfg, ZonedDateTime now) {
        if (!cfg.isAtivo()) return false;
        LocalDate today = now.toLocalDate();
        if (!isDiaAgendado(cfg, today)) return false;
        if (now.toLocalTime().isBefore(parseHoraOuPadrao(cfg.getHora()))) return false;
        return !today.equals(cfg.getUltimoDiaProcessado());
    }

    static boolean isDiaAgendado(DiscrepanciaAvisoConfig cfg, LocalDate day) {
        if (!JiraHoursDigestService.isBusinessDay(day)) return false;
        if ("SEMANAL".equals(cfg.getFrequencia())) return parseDias(cfg.getDiasSemana()).contains(day.getDayOfWeek().getValue());
        return true;
    }

    /** Feriado cadastrado pela squad: hoje não sai aviso (sai no próximo dia agendado). */
    private boolean feriado(String squadId, LocalDate day) {
        return calendarService != null && calendarService.forSquad(squadId, day, day).isHoliday(day);
    }

    /** Opcional: montagem manual (testes) roda sem calendário. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SquadCalendarService calendarService;

    void processar(DiscrepanciaAvisoConfig cfg, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        String squadId = cfg.getSquadId();
        Squad squad = squadService.getSquad(squadId).orElse(null);
        if (squad == null) {
            fechar(cfg, today, false, "Squad não encontrada.", now);
            return;
        }
        if (feriado(squadId, today)) {
            fechar(cfg, today, false, "Feriado da squad: nada enviado.", now);
            return;
        }
        SquadDiscrepanciasService.Resultado r = discrepanciasService.resumoParaAviso(squad, today);
        List<String> tipos = parseTipos(cfg.getTipos());
        if (contar(r, tipos) == 0) {
            fechar(cfg, today, false, "Sem discrepâncias: nada enviado.", now);
            return;
        }

        boolean enviou = false;
        StringBuilder res = new StringBuilder();
        if (cfg.isCanalChat()) {
            SquadChatService.Delivery d = chatService.postNow(squadId, composeChatBody(squad, r, tipos, publicUrl));
            res.append("Chat: ").append(d);
            enviou |= d == SquadChatService.Delivery.SENT;
        }
        if (cfg.isCanalSino()) {
            try {
                Set<String> leaders = new java.util.LinkedHashSet<>(squadHoursService.leadershipUserIds(squad));
                // Quem ligou o panorama da squad no proprio aviso recebe por la: sem duplicidade.
                for (DiscrepanciaAvisoPessoal p : pessoalRepository.findBySquadIdAndAtivoTrueAndEscopo(squadId, DiscrepanciaAvisoPessoalService.SQUAD)) {
                    leaders.remove(p.getUserId());
                }
                Set<String> notified = leaders.isEmpty() ? Set.of() : notificationService.notifyUsers(leaders,
                        new NotificationService.Draft(Notification.REMINDER, "Discrepâncias da sprint", composeSinoText(r, tipos),
                                link(squadId), null, squadId, "DISCREPANCIA_AVISO:" + squadId + ":" + today),
                        UserSignalService.NOTIFICATION);
                if (res.length() > 0) res.append("; ");
                res.append("Sino: ").append(notified.size()).append(" pessoa(s)");
                enviou |= !notified.isEmpty();
            } catch (RuntimeException e) {
                log.error("[discrepancias-aviso] squad {}: sino falhou: {}", squadId, e.getClass().getSimpleName());
                if (res.length() > 0) res.append("; ");
                res.append("Sino: FALHOU");
            }
        }
        fechar(cfg, today, enviou, res.toString(), now);
        log.info("[discrepancias-aviso] squad {} {}: {}", squadId, today, res);
    }

    private void fechar(DiscrepanciaAvisoConfig cfg, LocalDate today, boolean enviou, String resultado, ZonedDateTime now) {
        cfg.setUltimoDiaProcessado(today);
        if (enviou) cfg.setUltimoEnvioEm(now.toLocalDateTime());
        cfg.setUltimoResultado(resultado.length() > 300 ? resultado.substring(0, 300) : resultado);
        repository.save(cfg);
    }

    // ---------------------------------------------------------------- texto (sem nomes de pessoas, sem horas)

    static int contar(SquadDiscrepanciasService.Resultado r, List<String> tipos) {
        int n = 0;
        for (SquadDiscrepanciasService.Resumo s : r.resumo()) if (tipos.contains(s.tipo())) n += s.quantidade();
        return n;
    }

    static String composeChatBody(Squad squad, SquadDiscrepanciasService.Resultado r, List<String> tipos, String publicUrl) {
        String nome = squad.getJiraProjectKey() != null && !squad.getJiraProjectKey().isBlank() ? squad.getJiraProjectKey() : squad.getName();
        StringBuilder sb = new StringBuilder("*Discrepâncias da sprint — ").append(nome).append("*");
        if (r.sprintNome() != null && !r.sprintNome().isBlank()) sb.append(" (").append(r.sprintNome()).append(")");
        int total = contar(r, tipos);
        if (total == 0) {
            sb.append("\nNenhuma discrepância nos tipos escolhidos.");
        } else {
            sb.append("\n").append(total).append(total == 1 ? " ponto de atenção:" : " pontos de atenção:");
        }
        for (SquadDiscrepanciasService.Resumo s : r.resumo()) {
            if (!tipos.contains(s.tipo()) || s.quantidade() == 0) continue;
            sb.append("\n\n*").append(s.titulo()).append("*: ").append(s.quantidade());
            int shown = 0;
            for (SquadDiscrepanciasService.Item i : r.itens()) {
                if (!s.tipo().equals(i.tipo())) continue;
                if (shown == MAX_ITENS_POR_TIPO) break;
                sb.append("\n• ").append(i.chave()).append(" — ").append(titulo(i.titulo()));
                shown++;
            }
            if (s.quantidade() > shown) sb.append("\n… e mais ").append(s.quantidade() - shown);
        }
        if (publicUrl != null && !publicUrl.isBlank()) {
            String base = publicUrl.trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            sb.append("\n\nAbrir no portal: ").append(base).append(link(squad.getId()));
        }
        return sb.toString();
    }

    static String composeSinoText(SquadDiscrepanciasService.Resultado r, List<String> tipos) {
        List<String> partes = new ArrayList<>();
        for (SquadDiscrepanciasService.Resumo s : r.resumo()) {
            if (tipos.contains(s.tipo()) && s.quantidade() > 0) partes.add(s.titulo() + ": " + s.quantidade());
        }
        return contar(r, tipos) + " discrepância(s) na sprint — " + String.join(", ", partes) + ".";
    }

    private static String titulo(String t) {
        String s = t == null ? "" : t.replaceAll("\\s+", " ").trim();
        return s.length() > MAX_TITULO ? s.substring(0, MAX_TITULO - 1) + "…" : s;
    }

    // ---------------------------------------------------------------- conversões e validação

    private Aviso toAviso(String squadId, DiscrepanciaAvisoConfig c, ZonedDateTime now) {
        boolean chat = chatService.status(squadId).configured();
        String ultimo = c.getUltimoEnvioEm() == null ? null : c.getUltimoEnvioEm().atZone(ZONE).toInstant().toString();
        String proximo = c.isAtivo() ? proximoEnvio(c, now) : null;
        return new Aviso(c.isAtivo(), c.getFrequencia(), parseDias(c.getDiasSemana()), c.getHora(), parseTipos(c.getTipos()),
                c.isCanalChat(), c.isCanalSino(), chat, ultimo, proximo);
    }

    /** Primeiro horário agendado depois de agora (ISO em UTC), ou null se não houver na próxima semana. */
    static String proximoEnvio(DiscrepanciaAvisoConfig c, ZonedDateTime now) {
        LocalTime hora = parseHoraOuPadrao(c.getHora());
        for (int i = 0; i <= 8; i++) {
            LocalDate d = now.toLocalDate().plusDays(i);
            if (!isDiaAgendado(c, d)) continue;
            ZonedDateTime at = ZonedDateTime.of(d, hora, now.getZone());
            if (at.isAfter(now)) return at.toInstant().toString();
        }
        return null;
    }

    static DiscrepanciaAvisoConfig padrao(String squadId) {
        return DiscrepanciaAvisoConfig.builder().squadId(squadId).ativo(false).frequencia("DIARIA")
                .diasSemana(joinInts(DIAS_UTEIS)).hora("08:00").tipos(String.join(",", TIPOS)).canalChat(true).canalSino(true).build();
    }

    static List<Integer> validarDias(List<Integer> in) {
        TreeSet<Integer> out = new TreeSet<>();
        for (Integer d : in) {
            if (d == null || d < 1 || d > 5) throw bad("Dia da semana inválido: use 1 (segunda) a 5 (sexta).");
            out.add(d);
        }
        return new ArrayList<>(out);
    }

    static String validarHora(String hora) {
        String h = hora == null ? "" : hora.trim();
        if (!h.matches("\\d{2}:\\d{2}")) throw bad("Hora inválida: use o formato HH:mm, entre 06:00 e 20:00.");
        LocalTime t;
        try {
            t = LocalTime.parse(h);
        } catch (DateTimeParseException e) {
            throw bad("Hora inválida: use o formato HH:mm, entre 06:00 e 20:00.");
        }
        if (t.isBefore(HORA_MIN) || t.isAfter(HORA_MAX)) throw bad("Hora fora do intervalo permitido: entre 06:00 e 20:00.");
        return h;
    }

    static List<String> validarTipos(List<String> in) {
        if (in.isEmpty()) throw bad("Escolha ao menos um tipo de discrepância.");
        List<String> out = new ArrayList<>();
        for (String t : in) {
            String n = t == null ? "" : t.trim().toUpperCase();
            if (!TIPOS.contains(n)) throw bad("Tipo de discrepância desconhecido: " + t);
            if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    static List<Integer> parseDias(String csv) {
        List<Integer> out = new ArrayList<>();
        if (csv == null) return out;
        for (String p : csv.split(",")) {
            try {
                if (!p.isBlank()) out.add(Integer.parseInt(p.trim()));
            } catch (NumberFormatException ignored) {
                // valor corrompido no banco: ignora
            }
        }
        return out;
    }

    static List<String> parseTipos(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null) return out;
        for (String p : csv.split(",")) if (!p.isBlank() && TIPOS.contains(p.trim())) out.add(p.trim());
        return out;
    }

    static String joinInts(List<Integer> l) {
        return String.join(",", l.stream().map(String::valueOf).toList());
    }

    static LocalTime parseHoraOuPadrao(String h) {
        try {
            return LocalTime.parse(h.trim());
        } catch (RuntimeException e) {
            return LocalTime.of(8, 0);
        }
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    /**
     * Regra única dos avisos da squad: só quem tem vínculo de liderança NESTA squad (o mesmo de
     * {@link AcompanhamentoAccess#leadSquadIds}). Administrador sem esse vínculo não configura: os avisos são de quem lidera.
     */
    private void requireLeadership(String squadId, String userId, String role) {
        if (!accessService.hasLeadershipLink(userId, squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança desta squad configura os avisos da squad.");
        }
    }
}
