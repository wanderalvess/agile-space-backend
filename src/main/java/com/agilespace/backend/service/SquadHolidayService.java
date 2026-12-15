package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadHoliday;
import com.agilespace.backend.repository.SquadHolidayRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Feriados da squad: cadastrados uma vez em Configurações › Datas. Quem calcula capacidade, cronograma ou horas
 * pergunta por {@link #between}, que já expande os feriados que se repetem todo ano.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadHolidayService {

    static final int MAX_LABEL = 120;

    public record HolidayView(String id, LocalDate day, String label, boolean recurring) {}

    /** Um dia de feriado já expandido (recorrentes repetidos por ano) dentro de um intervalo. */
    public record HolidayDay(LocalDate day, String label) {}

    public record CreateRequest(LocalDate day, String label, Boolean recurring) {}

    private final SquadHolidayRepository repository;

    @Transactional(readOnly = true)
    public List<HolidayView> list(String squadId) {
        return repository.findBySquadIdOrderByDayAsc(squadId).stream().map(SquadHolidayService::view).toList();
    }

    @Transactional
    public HolidayView add(String squadId, CreateRequest req, String userId) {
        if (req == null || req.day() == null) throw unprocessable("Informe o dia do feriado.");
        String label = req.label() == null ? null : req.label().trim();
        if (label != null && label.isEmpty()) label = null;
        if (label != null && label.length() > MAX_LABEL) throw unprocessable("Nome do feriado muito longo (máx. " + MAX_LABEL + ").");
        boolean recurring = req.recurring() == null || req.recurring();
        SquadHoliday incoming = SquadHoliday.builder().day(req.day()).recurring(recurring).build();
        for (SquadHoliday h : repository.findBySquadIdOrderByDayAsc(squadId)) {
            if (req.day().equals(h.occurrenceIn(req.day().getYear()))
                    || h.getDay().equals(incoming.occurrenceIn(h.getDay().getYear()))) {
                throw unprocessable("Esse dia já está na lista de feriados.");
            }
        }
        SquadHoliday saved = repository.save(SquadHoliday.builder()
                .id(UUID.randomUUID().toString()).squadId(squadId).day(req.day()).label(label)
                .recurring(recurring).createdBy(userId).createdAt(LocalDateTime.now()).build());
        return view(saved);
    }

    @Transactional
    public void remove(String squadId, String holidayId) {
        SquadHoliday h = repository.findByIdAndSquadId(holidayId, squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Feriado não encontrado."));
        repository.delete(h);
    }

    /**
     * Dias de feriado da squad entre as datas (inclusive), dia para nome. Nunca lança: falha de leitura devolve vazio,
     * para Capacidade, Acompanhamento e avisos continuarem funcionando sem feriados da squad.
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, String> between(String squadId, LocalDate from, LocalDate to) {
        Map<LocalDate, String> out = new TreeMap<>();
        if (squadId == null || from == null || to == null || to.isBefore(from)) return out;
        try {
            for (SquadHoliday h : repository.findBySquadIdOrderByDayAsc(squadId)) {
                for (int y = from.getYear(); y <= to.getYear(); y++) {
                    LocalDate d = h.occurrenceIn(y);
                    if (d != null && !d.isBefore(from) && !d.isAfter(to)) {
                        out.putIfAbsent(d, h.getLabel() == null ? "" : h.getLabel());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("[feriados] feriados da squad {} não lidos: {}", squadId, e.getMessage());
            return new TreeMap<>();
        }
        return out;
    }

    /** Mesmo que {@link #between}, em lista ordenada, pronta para a API. */
    public List<HolidayDay> daysBetween(String squadId, LocalDate from, LocalDate to) {
        return between(squadId, from, to).entrySet().stream()
                .map(e -> new HolidayDay(e.getKey(), e.getValue())).toList();
    }

    private static HolidayView view(SquadHoliday h) {
        return new HolidayView(h.getId(), h.getDay(), h.getLabel(), h.isRecurring());
    }

    private static ResponseStatusException unprocessable(String msg) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, msg);
    }
}
