package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.AcompanhamentoPrefService;
import com.agilespace.backend.service.JiraHoursDigestService;
import com.agilespace.backend.service.SquadHoursService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Avisos do painel Acompanhamento para quem lidera squads: o que cada pessoa quer receber no sino (por squad, e se prefere
 * um aviso só por dia) e o "Enviar agora", que relê o Jira e reenvia o status ao sino de quem pediu e ao Google Chat da
 * squad. Tudo é de quem lidera a squad (403 caso contrário). Ver docs/acompanhamento-api.md.
 */
@RestController
@RequestMapping("/api/me/acompanhamento/avisos")
@RequiredArgsConstructor
public class AcompanhamentoAvisosController {

    /** Intervalo mínimo entre dois "Enviar agora" da mesma pessoa na mesma squad: o botão não vira disparador de mensagens. */
    static final long SEND_COOLDOWN_MILLIS = 60_000L;

    private final AcompanhamentoAccess access;
    private final AcompanhamentoPrefService prefService;
    private final SquadRepository squadRepository;
    private final JiraHoursDigestService digestService;
    private final SquadHoursService squadHoursService;

    private final Map<String, Long> lastSend = new ConcurrentHashMap<>();

    /** Uma squad da lista de avisos. */
    public record SquadAvisos(String squadId, String key, String name, boolean hoursDigest, boolean riskAlert) { }

    public record AvisosResponse(boolean consolidate, List<SquadAvisos> squads) { }

    public record SquadChange(String squadId, Boolean hoursDigest, Boolean riskAlert) { }

    public record AvisosRequest(Boolean consolidate, List<SquadChange> squads) { }

    public record SendNowResponse(LocalDate day, int people, String chat, String at) { }

    @GetMapping
    public ResponseEntity<AvisosResponse> get(HttpServletRequest request) {
        User user = access.currentUser(request);
        return noStore(build(user.getId(), withJira(access.leadSquadIds(user))));
    }

    @PutMapping
    public ResponseEntity<AvisosResponse> save(@RequestBody AvisosRequest body, HttpServletRequest request) {
        User user = access.currentUser(request);
        List<Squad> squads = withJira(access.leadSquadIds(user));
        List<String> ids = squads.stream().map(Squad::getId).toList();
        Map<String, AcompanhamentoPrefService.SquadPref> current = new LinkedHashMap<>();
        for (AcompanhamentoPrefService.SquadPref p : prefService.prefsOf(user.getId(), ids).squads()) current.put(p.squadId(), p);
        List<AcompanhamentoPrefService.SquadPref> changes = new ArrayList<>();
        if (body != null && body.squads() != null) {
            for (SquadChange c : body.squads()) {
                AcompanhamentoPrefService.SquadPref old = c == null ? null : current.get(c.squadId());
                if (old == null) continue; // squad que a pessoa não lidera (ou sem Jira): ignorada
                changes.add(new AcompanhamentoPrefService.SquadPref(old.squadId(),
                        c.hoursDigest() == null ? old.hoursDigest() : c.hoursDigest(),
                        c.riskAlert() == null ? old.riskAlert() : c.riskAlert()));
            }
        }
        prefService.save(user.getId(), body == null ? null : body.consolidate(), changes, ids);
        return noStore(build(user.getId(), squads));
    }

    @PostMapping("/{squadId}/enviar-agora")
    public ResponseEntity<SendNowResponse> sendNow(@PathVariable String squadId, HttpServletRequest request) {
        User user = access.currentUser(request);
        if (!access.leadSquadIds(user).contains(squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança da squad pode reenviar o status.");
        }
        Squad squad = squadRepository.findById(squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad não encontrada."));
        if (squad.getJiraProjectKey() == null || squad.getJiraProjectKey().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta squad ainda não tem projeto do Jira configurado.");
        }
        String key = user.getId() + ":" + squadId;
        long now = System.currentTimeMillis();
        Long last = lastSend.get(key);
        if (last != null && now - last < SEND_COOLDOWN_MILLIS) {
            long wait = (SEND_COOLDOWN_MILLIS - (now - last) + 999) / 1000;
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "O status desta squad acabou de ser enviado. Espere " + wait + " s para enviar de novo.");
        }
        lastSend.put(key, now);

        JiraHoursDigestService.SendNow r = digestService.sendNow(squad, user.getId(),
                LocalDate.now(squadHoursService.zone()), squadHoursService.zone());
        // 4xx (e não 5xx): o ErrorMessageAdvice só leva o texto das 4xx ao navegador, e a pessoa precisa ler o motivo.
        switch (r.outcome()) {
            case HOLIDAY -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "O último dia útil foi feriado da squad; não há horas a enviar.");
            case NO_TOKEN -> throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY,
                    "Nenhum token do Jira disponível para ler as horas desta squad. Conecte o Jira no seu perfil.");
            case NO_PEOPLE -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A squad não tem pessoas com conta do Jira para mostrar.");
            default -> { }
        }
        return noStore(new SendNowResponse(r.day(), r.people(), r.chat().name(), r.at()));
    }

    private List<Squad> withJira(Set<String> ids) {
        List<Squad> out = new ArrayList<>();
        for (Squad s : squadRepository.findAllById(ids)) {
            if (s.getJiraProjectKey() != null && !s.getJiraProjectKey().isBlank()) out.add(s);
        }
        out.sort(Comparator.comparing(s -> s.getJiraProjectKey().toLowerCase()));
        return out;
    }

    private AvisosResponse build(String userId, List<Squad> squads) {
        List<String> ids = squads.stream().map(Squad::getId).toList();
        AcompanhamentoPrefService.UserPrefs prefs = prefService.prefsOf(userId, ids);
        Map<String, Squad> byId = new LinkedHashMap<>();
        for (Squad s : squads) byId.put(s.getId(), s);
        List<SquadAvisos> list = new ArrayList<>();
        for (AcompanhamentoPrefService.SquadPref p : prefs.squads()) {
            Squad s = byId.get(p.squadId());
            list.add(new SquadAvisos(p.squadId(), s.getJiraProjectKey(), s.getName(), p.hoursDigest(), p.riskAlert()));
        }
        return new AvisosResponse(prefs.consolidate(), list);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
    }
}
