package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.service.SquadResumoService.Card;
import com.agilespace.backend.service.SquadResumoService.Item;
import com.agilespace.backend.service.SquadResumoService.Variacao;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Cartões do "Meu painel" que não saem do retrato diário e por isso não cabem no catálogo de {@link SquadResumoService}:
 * quem ficou sem apontar horas no último dia útil e quem está acima da capacidade. Os dois são só da liderança (mostram
 * pessoas). Mesma forma de resposta dos outros cartões; sem dado suficiente o cartão volta {@code sem-dado}, nunca zero.
 */
@Service
@RequiredArgsConstructor
public class SquadPainelService {

    public static final String SEM_APONTAMENTO = "sem-apontamento";
    public static final String CAPACIDADE = "capacidade";

    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM");
    /** Acima disto a carga é "alta" (mesmo limite do cockpit da sprint). */
    private static final double CARGA_ALTA = SquadCockpitService.LOAD_HIGH;

    private final SquadCockpitService cockpit;
    private final SquadService squadService;
    private final com.agilespace.backend.repository.SquadWorklogSyncRepository worklogSyncRepository;

    public static boolean isCustom(String cardId) {
        return SEM_APONTAMENTO.equals(cardId) || CAPACIDADE.equals(cardId);
    }

    public Card card(String cardId, String squadId, String userId, String role, boolean leadership, LocalDate today) {
        if (!isCustom(cardId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Cartão desconhecido.");
        if (!leadership) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Este cartão é só da liderança da squad.");
        Squad squad = squadService.getSquad(squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
        if (SEM_APONTAMENTO.equals(cardId)) {
            return semApontamento(cockpit.loadInputs(squad, squadId, true, today), cockpit.hoursRoster(squadId),
                    worklogSyncRepository.findById(squadId).orElse(null));
        }
        return capacidade(cockpit.load(squadId, userId, role, today).pessoas());
    }

    /** Último dia útil antes de hoje que não foi feriado da squad; {@code null} se não há (calendário vazio). */
    static LocalDate ultimoDiaUtil(LocalDate today, SquadCalendarService.Calendar cal) {
        for (int i = 1; i <= 10; i++) {
            LocalDate d = today.minusDays(i);
            if (SquadHoursService.isBusinessDay(d) && !cal.isHoliday(d)) return d;
        }
        return null;
    }

    /** Conta pura: quem devia ter lançado no último dia útil (não estava de folga) e não lançou nada. */
    static Card semApontamento(SquadCockpitService.Inputs in, List<SquadMember> roster) {
        return semApontamento(in, roster, null, false);
    }

    static Card semApontamento(SquadCockpitService.Inputs in, List<SquadMember> roster, com.agilespace.backend.domain.SquadWorklogSync sync) {
        return semApontamento(in, roster, sync, true);
    }

    /**
     * {@code conferirLeitura}: só afirma "não lançou" se a leitura de horas do Jira cobre o dia e foi feita depois dele;
     * senão quem lançou depois da última leitura apareceria com 0 h.
     */
    static Card semApontamento(SquadCockpitService.Inputs in, List<SquadMember> roster, com.agilespace.backend.domain.SquadWorklogSync sync, boolean conferirLeitura) {
        LocalDate dia = ultimoDiaUtil(in.today(), in.calendar());
        if (dia == null || in.sprintStart() == null || dia.isBefore(in.sprintStart())
                || (in.sprintEnd() != null && dia.isAfter(in.sprintEnd())) || roster.isEmpty()) {
            return semDado(SEM_APONTAMENTO, "Horas sem apontamento", "pessoas",
                    "Sem dado: não há um dia útil da sprint anterior a hoje para conferir.");
        }
        if (conferirLeitura && !PersonalAlertService.leituraRecente(sync, dia)) {
            return semDado(SEM_APONTAMENTO, "Horas sem apontamento", "pessoas",
                    "Sem dado: as horas de " + dia.format(BR) + " ainda não foram lidas do Jira. Abra o Acompanhamento para atualizar.");
        }
        List<Item> faltando = new ArrayList<>();
        int conferidas = 0;
        for (SquadMember m : roster) {
            String acc = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            if (in.calendar().isOff(acc, dia)) continue;
            conferidas++;
            long sec = 0;
            for (SquadWorklogDay w : in.worklogs()) {
                if (w.getAuthorId() != null && acc.equals(w.getAuthorId().toLowerCase(Locale.ROOT)) && dia.equals(w.getWorkDay())) {
                    sec += w.getSeconds();
                }
            }
            if (sec == 0) faltando.add(new Item(m.getDisplayName() == null ? "Pessoa do time" : m.getDisplayName(), 0.0, null));
        }
        if (conferidas == 0) {
            return semDado(SEM_APONTAMENTO, "Horas sem apontamento", "pessoas",
                    "Sem dado: ninguém devia ter lançado horas em " + dia.format(BR) + ".");
        }
        faltando.sort(Comparator.comparing(Item::rotulo, String.CASE_INSENSITIVE_ORDER));
        int n = faltando.size();
        String texto = n == 0 ? "Todas as " + conferidas + " pessoas lançaram horas em " + dia.format(BR) + "."
                : n + (n == 1 ? " pessoa não lançou" : " pessoas não lançaram") + " horas em " + dia.format(BR)
                + ", de " + conferidas + " que deviam.";
        return new Card(SEM_APONTAMENTO, "Horas sem apontamento", SquadResumoService.OK, (double) n, "pessoas",
                "em " + dia.format(BR), texto, new Variacao(null, null), null, faltando);
    }

    /** Conta pura: carga de cada pessoa (restante sobre o que cabe nos dias que faltam); destaca quem passa de 120%. */
    static Card capacidade(List<SquadCockpitService.Pessoa> pessoas) {
        List<Item> itens = new ArrayList<>();
        int altas = 0;
        for (SquadCockpitService.Pessoa p : pessoas) {
            if (p.cargaPercentual() == null) continue;
            if (p.cargaPercentual() > CARGA_ALTA) altas++;
            itens.add(new Item(p.nome() == null ? "Pessoa do time" : p.nome(), p.cargaPercentual(), null));
        }
        if (itens.isEmpty()) {
            return semDado(CAPACIDADE, "Capacidade da sprint", "pessoas",
                    "Sem dado: ainda não há horas restantes e dias livres para calcular a carga.");
        }
        itens.sort(Comparator.comparing(Item::valor, Comparator.reverseOrder()));
        String texto = altas == 0 ? "Ninguém está acima de " + (int) CARGA_ALTA + "% da capacidade."
                : altas + (altas == 1 ? " pessoa está" : " pessoas estão") + " acima de " + (int) CARGA_ALTA
                + "% da capacidade. Vale redistribuir.";
        return new Card(CAPACIDADE, "Capacidade da sprint", SquadResumoService.OK, (double) altas, "pessoas", "hoje",
                texto, new Variacao(null, null), null, itens);
    }

    private static Card semDado(String id, String titulo, String unidade, String texto) {
        return new Card(id, titulo, SquadResumoService.SEM_DADO, null, unidade, "hoje", texto, new Variacao(null, null), null, List.of());
    }
}
