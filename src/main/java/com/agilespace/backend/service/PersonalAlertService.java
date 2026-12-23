package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.PersonalAlert;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.SquadWorklogSync;
import com.agilespace.backend.repository.PersonalAlertRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.repository.SquadWorklogSyncRepository;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Avisos pessoais, escolhidos por quem recebe: lembrete de horas (não lançou no último dia útil), itens meus parados há
 * X dias e resumo semanal da sprint. Nascem desligados e falam só da própria pessoa, nunca de colegas. Chegam no sino
 * e, se ela configurou, no Google Chat pessoal. Sem leitura recente das horas o lembrete não afirma "0 h": não envia.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PersonalAlertService {

    public static final String LEMBRETE_HORAS = "LEMBRETE_HORAS";
    public static final String MEUS_PARADOS = "MEUS_PARADOS";
    public static final String RESUMO_SEMANAL = "RESUMO_SEMANAL";
    public static final List<String> TIPOS = List.of(LEMBRETE_HORAS, MEUS_PARADOS, RESUMO_SEMANAL);
    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String LINK = "/squad/metricas?pergunta=meutrabalho";
    static final String MSG_SEM_JIRA = "Conecte o seu Jira em Meu perfil › Jira para receber estes avisos.";
    static final int MAX_CHAVES = 3;
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM");

    private final PersonalAlertRepository repository;
    private final UserRepository userRepository;
    private final SquadMemberRepository memberRepository;
    private final SquadService squadService;
    private final SquadCalendarService calendarService;
    private final SquadWorklogDayRepository worklogRepository;
    private final SquadWorklogSyncRepository worklogSyncRepository;
    private final NotificationService notificationService;
    private final UserChatService userChatService;
    private final MeuTrabalhoService meuTrabalhoService;

    // ---------------------------------------------------------------- contrato

    public record Aviso(String tipo, String titulo, String descricao, boolean ativo, String hora, Integer diaSemana,
                        Integer limiteDias, boolean contaJiraCadastrada, String ultimoEnvioEm, String ultimoResultado,
                        String proximoEnvioEm) {}

    public record Request(Boolean ativo, String hora, Integer diaSemana, Integer limiteDias) {}

    public record Teste(boolean enviado, String texto, String canais) {}

    /** O que o aviso diz; vazio quando não há nada a avisar (nunca se manda um "tudo certo"). */
    record Texto(String titulo, String corpo) {}

    // ---------------------------------------------------------------- endpoints

    public List<Aviso> listar(String userId) {
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        boolean jira = !membros(userId).isEmpty();
        Map<String, PersonalAlert> salvos = new LinkedHashMap<>();
        for (PersonalAlert p : repository.findByUserId(userId)) salvos.put(p.getTipo(), p);
        List<Aviso> out = new ArrayList<>();
        for (String tipo : TIPOS) out.add(toAviso(salvos.getOrDefault(tipo, padrao(userId, tipo)), jira, now));
        return out;
    }

    public Aviso salvar(String userId, String tipo, Request req) {
        requireTipo(tipo);
        if (req == null) throw bad("Corpo ausente.");
        PersonalAlert p = repository.findByUserIdAndTipo(userId, tipo).orElseGet(() -> padrao(userId, tipo));
        boolean ativo = req.ativo() != null ? req.ativo() : p.isAtivo();
        String hora = req.hora() != null ? req.hora().trim() : p.getHora();
        validarHora(hora);
        Integer dia = req.diaSemana() != null ? req.diaSemana() : p.getDiaSemana();
        Integer limite = req.limiteDias() != null ? req.limiteDias() : p.getLimiteDias();
        if (RESUMO_SEMANAL.equals(tipo) && (dia == null || dia < 1 || dia > 5)) throw bad("Dia da semana: use de segunda (1) a sexta (5).");
        if (MEUS_PARADOS.equals(tipo) && (limite == null || limite < 1 || limite > 30)) throw bad("Limite de dias: use de 1 a 30.");
        boolean jira = !membros(userId).isEmpty();
        if (ativo && !jira) throw new ResponseStatusException(HttpStatus.CONFLICT, MSG_SEM_JIRA);

        ZonedDateTime now = ZonedDateTime.now(ZONE);
        p.setAtivo(ativo);
        p.setHora(hora);
        p.setDiaSemana(RESUMO_SEMANAL.equals(tipo) ? dia : null);
        p.setLimiteDias(MEUS_PARADOS.equals(tipo) ? limite : null);
        p.setConfiguradoEm(now.toLocalDateTime());
        // Ligou depois do horário de hoje: começa na próxima janela, sem disparar de imediato.
        if (ativo && isDiaAgendado(p, now.toLocalDate()) && !now.toLocalTime().isBefore(LocalTime.parse(hora))) {
            p.setUltimoDiaProcessado(now.toLocalDate());
        }
        return toAviso(repository.save(p), jira, now);
    }

    /** Manda agora o aviso de verdade (com os dados de hoje) para a pessoa ver como fica; sem nada a avisar, diz o motivo. */
    public Teste testar(String userId, String tipo) {
        requireTipo(tipo);
        PersonalAlert p = repository.findByUserIdAndTipo(userId, tipo).orElseGet(() -> padrao(userId, tipo));
        if (membros(userId).isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, MSG_SEM_JIRA);
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        Optional<Texto> t = compor(p, now);
        if (t.isEmpty()) return new Teste(false, "Nada a avisar agora: " + motivoVazio(tipo), "");
        String canais = enviar(userId, t.get(), tipo + ":teste:" + now.toInstant().toEpochMilli());
        return new Teste(true, t.get().corpo(), canais);
    }

    // ---------------------------------------------------------------- agendador

    /** Avalia todos os avisos ligados. Falha em um não derruba os outros. Devolve quantos processou. */
    public int rodar(ZonedDateTime now) {
        int n = 0;
        for (PersonalAlert p : repository.findByAtivoTrue()) {
            if (!isDevido(p, now)) continue;
            try {
                processar(p, now);
                n++;
            } catch (Exception e) {
                log.error("[aviso-pessoal] {}: falhou: {}", p.getTipo(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    static boolean isDevido(PersonalAlert p, ZonedDateTime now) {
        if (!p.isAtivo()) return false;
        LocalDate today = now.toLocalDate();
        if (!isDiaAgendado(p, today)) return false;
        if (now.toLocalTime().isBefore(parseHora(p.getHora()))) return false;
        return !today.equals(p.getUltimoDiaProcessado());
    }

    static boolean isDiaAgendado(PersonalAlert p, LocalDate day) {
        if (!SquadHoursService.isBusinessDay(day)) return false;
        if (RESUMO_SEMANAL.equals(p.getTipo())) {
            return p.getDiaSemana() != null && day.getDayOfWeek().getValue() == p.getDiaSemana();
        }
        return true;
    }

    void processar(PersonalAlert p, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        // Quem saiu (conta desativada) não recebe mais nada, nem no Google Chat pessoal.
        if (userRepository.findById(p.getUserId()).filter(u -> !u.isActive()).isPresent()) {
            fechar(p, today, false, "Conta desativada: nada enviado.", now);
            return;
        }
        if (membros(p.getUserId()).isEmpty()) {
            fechar(p, today, false, "Conta do Jira não cadastrada: nada enviado.", now);
            return;
        }
        if (feriadoHoje(membros(p.getUserId()), today)) {
            fechar(p, today, false, "Feriado da squad: nada enviado.", now);
            return;
        }
        Optional<Texto> t = compor(p, now);
        if (t.isEmpty()) {
            fechar(p, today, false, "Nada a avisar: " + motivoVazio(p.getTipo()), now);
            return;
        }
        String canais = enviar(p.getUserId(), t.get(), p.getTipo() + ":" + today);
        fechar(p, today, !canais.startsWith("Sino: 0"), canais, now);
    }

    private String enviar(String userId, Texto t, String chave) {
        Set<String> enviados = notificationService.notifyUsers(List.of(userId),
                new NotificationService.Draft(Notification.REMINDER, t.titulo(), t.corpo(), LINK, null, null,
                        "AVISO_PESSOAL:" + chave + ":" + userId),
                UserSignalService.NOTIFICATION);
        String canais = "Sino: " + enviados.size() + " pessoa(s)";
        if (!enviados.isEmpty()) {
            var chat = userChatService.send(userId, t.titulo() + ": " + t.corpo());
            if (chat.isPresent()) canais += chat.get().ok() ? "; Meu Chat: enviado" : "; Meu Chat: FALHOU";
        }
        return canais;
    }

    /**
     * Grava só o resultado do dia sobre a linha relida: a pessoa pode ter mudado o aviso (desligado, outro horário)
     * enquanto a rodada processava os outros, e a cópia carregada no começo não pode desfazer isso.
     */
    private void fechar(PersonalAlert p, LocalDate today, boolean enviou, String resultado, ZonedDateTime now) {
        PersonalAlert atual = p.getId() == null ? p : repository.findById(p.getId()).orElse(p);
        atual.setUltimoDiaProcessado(today);
        if (enviou) atual.setUltimoEnvioEm(now.toLocalDateTime());
        atual.setUltimoResultado(resultado.length() > 300 ? resultado.substring(0, 300) : resultado);
        repository.save(atual);
    }

    /** Feriado em alguma squad da pessoa: o aviso não sai (a descrição promete "dia útil"). */
    private boolean feriadoHoje(List<SquadMember> meus, LocalDate today) {
        for (SquadMember m : meus) {
            if (calendarService.forSquad(m.getSquadId(), today, today).isHoliday(today)) return true;
        }
        return false;
    }

    /** Todas as identificações da pessoa no Jira (conta do cadastro e a de cada squad), em minúsculas. */
    private Set<String> idsDaPessoa(String userId, List<SquadMember> meus) {
        Set<String> ids = new java.util.HashSet<>();
        for (SquadMember m : meus) if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) ids.add(m.getJiraAccountId().trim().toLowerCase(Locale.ROOT));
        userRepository.findById(userId).map(User::getJiraAccountId).filter(j -> j != null && !j.isBlank())
                .ifPresent(j -> ids.add(j.trim().toLowerCase(Locale.ROOT)));
        return ids;
    }

    private static boolean ehDela(String id, Set<String> ids) {
        return id != null && ids.contains(id.trim().toLowerCase(Locale.ROOT));
    }

    // ---------------------------------------------------------------- dados da pessoa

    /** As linhas do time que são desta pessoa (a conta do Jira em cada squad). Regra única: {@link JiraIdentityService}. */
    private List<SquadMember> membros(String userId) {
        return JiraIdentityService.linhasDaPessoa(memberRepository, userRepository, userId);
    }

    private Optional<Texto> compor(PersonalAlert p, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        List<SquadMember> meus = membros(p.getUserId());
        return switch (p.getTipo()) {
            case LEMBRETE_HORAS -> lembreteHoras(p.getUserId(), meus, today);
            case MEUS_PARADOS -> meusParados(meus, idsDaPessoa(p.getUserId(), meus), p.getLimiteDias() == null ? 3 : p.getLimiteDias());
            case RESUMO_SEMANAL -> resumoSemanal(meus, idsDaPessoa(p.getUserId(), meus), today);
            default -> Optional.empty();
        };
    }

    /**
     * Lê no Jira, na hora e com o token da própria pessoa, as horas dela no último dia útil, em qualquer projeto: quem
     * está em mais de uma squad ou lançou depois da última leitura do Acompanhamento não recebe um "0 h" falso.
     * Folga, ausência ou feriado em alguma squad dela: nada a cobrar. Sem token ou com o Jira fora: não envia.
     */
    private Optional<Texto> lembreteHoras(String userId, List<SquadMember> meus, LocalDate today) {
        LocalDate dia = null;
        for (SquadMember m : meus) {
            SquadCalendarService.Calendar cal = calendarService.forSquad(m.getSquadId(), today.minusDays(10), today);
            LocalDate d = SquadPainelService.ultimoDiaUtil(today, cal);
            if (d == null) continue;
            if (cal.isOff(m.getJiraAccountId().toLowerCase(Locale.ROOT), d)) return Optional.empty();
            if (dia == null || d.isAfter(dia)) dia = d;
        }
        if (dia == null) return Optional.empty();
        try {
            return textoHoras(dia, meuTrabalhoService.listar(userId, dia, dia).horasTotais());
        } catch (RuntimeException e) {
            log.info("[aviso-pessoal] lembrete de horas sem leitura do Jira: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** A leitura só vale se foi feita depois de o dia terminar e cobre o dia: senão "0 h" poderia ser só atraso do sync. */
    static boolean leituraRecente(SquadWorklogSync sync, LocalDate dia) {
        return sync != null && SquadWorklogSync.OK.equals(sync.getStatus()) && sync.getSyncedAt() != null
                && !sync.getSyncedAt().isBefore(dia.plusDays(1).atStartOfDay())
                && sync.getWindowFrom() != null && sync.getWindowTo() != null
                && !dia.isBefore(sync.getWindowFrom()) && !dia.isAfter(sync.getWindowTo());
    }

    static Optional<Texto> textoHoras(LocalDate dia, double horas) {
        if (horas > 0) return Optional.empty();
        return Optional.of(new Texto("Lembrete de horas", "Você não registrou horas em " + dia.format(BR)
                + " no Jira. Se trabalhou nesse dia, lance as horas para a sprint ficar certa."));
    }

    private Optional<Texto> meusParados(List<SquadMember> meus, Set<String> ids, int limite) {
        List<SquadIssueSnapshot> meusItens = new ArrayList<>();
        Set<String> vistas = new java.util.HashSet<>();
        for (SquadMember m : meus) {
            if (!vistas.add(m.getSquadId())) continue;
            Squad squad = squadService.getSquad(m.getSquadId()).orElse(null);
            if (squad == null || squad.getActiveSprintId() == null) continue;
            for (SquadIssueSnapshot i : squadService.getIssues(m.getSquadId(), squad.getActiveSprintId())) {
                if (ehDela(i.getAssigneeId(), ids)) meusItens.add(i);
            }
        }
        return textoParados(meusItens, limite);
    }

    static Optional<Texto> textoParados(List<SquadIssueSnapshot> meusItens, int limite) {
        List<String> chaves = new ArrayList<>();
        int maisAntigo = 0;
        for (SquadIssueSnapshot i : meusItens) {
            if ("done".equals(i.getStatusCategory()) || i.getStaleSinceDays() == null || i.getStaleSinceDays() < limite) continue;
            if (!chaves.contains(i.getJiraKey())) chaves.add(i.getJiraKey());
            maisAntigo = Math.max(maisAntigo, i.getStaleSinceDays());
        }
        if (chaves.isEmpty()) return Optional.empty();
        StringBuilder sb = new StringBuilder(chaves.size() == 1 ? "1 item seu está parado" : chaves.size() + " itens seus estão parados")
                .append(" há ").append(limite).append(limite == 1 ? " dia" : " dias").append(" ou mais (o mais antigo, há ")
                .append(maisAntigo).append(maisAntigo == 1 ? " dia" : " dias").append("). Ex.: ")
                .append(String.join(", ", chaves.subList(0, Math.min(MAX_CHAVES, chaves.size()))));
        if (chaves.size() > MAX_CHAVES) sb.append(" e mais ").append(chaves.size() - MAX_CHAVES);
        return Optional.of(new Texto("Seus itens parados", sb.append('.').toString()));
    }

    private Optional<Texto> resumoSemanal(List<SquadMember> meus, Set<String> ids, LocalDate today) {
        int concl = 0, andam = 0, afazer = 0;
        double restH = 0;
        String sprintNome = null;
        Double horasSemana = null;
        Integer diasRestantes = null;
        LocalDate segunda = today.with(DayOfWeek.MONDAY);
        Set<String> vistas = new java.util.HashSet<>();
        for (SquadMember m : meus) {
            // Duas linhas na mesma squad (a do Jira e uma criada à mão) contariam os itens em dobro.
            if (!vistas.add(m.getSquadId())) continue;
            Squad squad = squadService.getSquad(m.getSquadId()).orElse(null);
            if (squad == null || squad.getActiveSprintId() == null) continue;
            List<SquadIssueSnapshot> daSprint = squadService.getIssues(m.getSquadId(), squad.getActiveSprintId());
            java.util.Map<String, Long> restantes = HorasUnicas.restante(daSprint);
            for (SquadIssueSnapshot i : daSprint) {
                if (!ehDela(i.getAssigneeId(), ids)) continue;
                if (sprintNome == null) sprintNome = i.getSprintName();
                if ("done".equals(i.getStatusCategory())) concl++;
                else {
                    if ("indeterminate".equals(i.getStatusCategory())) andam++; else afazer++;
                    restH += restantes.getOrDefault(i.getJiraKey(), 0L) / 3600.0;
                }
            }
            SquadWorklogSync sync = worklogSyncRepository.findById(m.getSquadId()).orElse(null);
            if (sync != null && SquadWorklogSync.OK.equals(sync.getStatus()) && sync.getWindowTo() != null && !sync.getWindowTo().isBefore(today.minusDays(1))) {
                double h = 0;
                for (SquadWorklogDay w : worklogRepository.findBySquadIdAndWorkDayBetween(m.getSquadId(), segunda, today)) {
                    if (ehDela(w.getAuthorId(), ids)) h += w.getSeconds() / 3600.0;
                }
                horasSemana = (horasSemana == null ? 0 : horasSemana) + h;
            }
            var datas = calendarService.sprintDates(squad);
            if (datas.isPresent() && !datas.get().end().isBefore(today)) {
                int n = SquadCalendarService.workingDays(today, datas.get().end(), calendarService.forSquad(m.getSquadId(), today, datas.get().end())).size();
                diasRestantes = diasRestantes == null ? n : Math.max(diasRestantes, n);
            }
        }
        return textoResumo(sprintNome, concl, andam, afazer, horasSemana, restH, diasRestantes);
    }

    static Optional<Texto> textoResumo(String sprintNome, int concl, int andam, int afazer, Double horasSemana, double restantesH, Integer diasUteisRestantes) {
        if (concl + andam + afazer == 0) return Optional.empty();
        StringBuilder sb = new StringBuilder(sprintNome == null || sprintNome.isBlank() ? "Sprint atual" : sprintNome).append(": ")
                .append(concl).append(concl == 1 ? " item seu concluído, " : " itens seus concluídos, ")
                .append(andam).append(" em andamento e ").append(afazer).append(" a fazer.");
        if (horasSemana != null) sb.append(" Horas lançadas nesta semana: ").append(hora(horasSemana)).append('.');
        if (restantesH > 0) sb.append(" Restam ").append(hora(restantesH)).append(" estimadas nos itens abertos.");
        if (diasUteisRestantes != null) sb.append(diasUteisRestantes == 1 ? " Falta " : " Faltam ").append(diasUteisRestantes).append(diasUteisRestantes == 1 ? " dia útil" : " dias úteis").append(" para o fim da sprint.");
        return Optional.of(new Texto("Resumo da semana", sb.toString()));
    }

    // ---------------------------------------------------------------- conversões

    static String hora(double h) {
        double r = Math.round(h * 10) / 10.0;
        return (r == Math.rint(r) ? String.valueOf((long) r) : String.format(Locale.forLanguageTag("pt-BR"), "%.1f", r)) + " h";
    }

    static String motivoVazio(String tipo) {
        return switch (tipo) {
            case LEMBRETE_HORAS -> "você tem horas no último dia útil, estava de folga, ou não foi possível ler o Jira com o seu token.";
            case MEUS_PARADOS -> "nenhum item seu está parado acima do limite.";
            default -> "você não tem itens na sprint atual.";
        };
    }

    private Aviso toAviso(PersonalAlert p, boolean jira, ZonedDateTime now) {
        String ultimo = p.getUltimoEnvioEm() == null ? null : p.getUltimoEnvioEm().atZone(ZONE).toInstant().toString();
        return new Aviso(p.getTipo(), titulo(p.getTipo()), descricao(p.getTipo()), p.isAtivo(), p.getHora(), p.getDiaSemana(),
                p.getLimiteDias(), jira, ultimo, p.getUltimoResultado(), p.isAtivo() ? proximoEnvio(p, now) : null);
    }

    static String titulo(String tipo) {
        return switch (tipo) {
            case LEMBRETE_HORAS -> "Lembrete de horas";
            case MEUS_PARADOS -> "Meus itens parados";
            default -> "Resumo semanal da sprint";
        };
    }

    static String descricao(String tipo) {
        return switch (tipo) {
            case LEMBRETE_HORAS -> "Em dia útil, no horário escolhido, avisa se você não registrou horas no Jira no dia útil anterior. Folga e feriado não contam.";
            case MEUS_PARADOS -> "Avisa quando um item no seu nome fica parado há muitos dias, no limite que você definir.";
            default -> "Uma vez por semana, no dia e hora escolhidos: seus itens concluídos, em andamento e a fazer, as horas da semana e quanto falta.";
        };
    }

    static String proximoEnvio(PersonalAlert p, ZonedDateTime now) {
        LocalTime hora = parseHora(p.getHora());
        // Já processado hoje (enviado ou nada a avisar): o próximo é a partir de amanhã, mesmo mudando o horário.
        int inicio = now.toLocalDate().equals(p.getUltimoDiaProcessado()) ? 1 : 0;
        for (int i = inicio; i <= 8; i++) {
            LocalDate d = now.toLocalDate().plusDays(i);
            if (!isDiaAgendado(p, d)) continue;
            ZonedDateTime at = ZonedDateTime.of(d, hora, now.getZone());
            if (at.isAfter(now)) return at.toInstant().toString();
        }
        return null;
    }

    static PersonalAlert padrao(String userId, String tipo) {
        return PersonalAlert.builder().userId(userId).tipo(tipo).ativo(false)
                .hora(RESUMO_SEMANAL.equals(tipo) ? "16:00" : "09:30")
                .diaSemana(RESUMO_SEMANAL.equals(tipo) ? 5 : null)
                .limiteDias(MEUS_PARADOS.equals(tipo) ? 3 : null).build();
    }

    static LocalTime parseHora(String h) {
        try {
            return LocalTime.parse(h.trim());
        } catch (RuntimeException e) {
            return LocalTime.of(9, 30);
        }
    }

    private static void validarHora(String h) {
        try {
            if (h == null || !h.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException();
            LocalTime.parse(h);
        } catch (RuntimeException e) {
            throw bad("Horário inválido: use HH:mm (por exemplo, 09:30).");
        }
    }

    private static void requireTipo(String tipo) {
        if (!TIPOS.contains(tipo)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Aviso desconhecido.");
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
