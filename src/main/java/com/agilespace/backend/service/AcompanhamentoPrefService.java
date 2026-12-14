package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserAcompanhamentoPref;
import com.agilespace.backend.domain.UserAcompanhamentoSetting;
import com.agilespace.backend.repository.UserAcompanhamentoPrefRepository;
import com.agilespace.backend.repository.UserAcompanhamentoSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * O que cada pessoa da liderança quer receber no sino (V109). Sem linha = tudo ligado, um aviso por squad: quem nunca
 * mexeu recebe exatamente o que recebia antes. Só vale para o sino; o Google Chat é configuração da squad.
 */
@Service
@RequiredArgsConstructor
public class AcompanhamentoPrefService {

    private final UserAcompanhamentoPrefRepository prefRepository;
    private final UserAcompanhamentoSettingRepository settingRepository;

    /** Preferência de uma squad. */
    public record SquadPref(String squadId, boolean hoursDigest, boolean riskAlert) { }

    /** O que a pessoa escolheu: {@code consolidate} = um aviso de horas por dia com todas as squads. */
    public record UserPrefs(boolean consolidate, List<SquadPref> squads) { }

    /** Preferências da pessoa para as squads dadas (na ordem dada), com tudo ligado onde ela nunca escolheu. */
    @Transactional(readOnly = true)
    public UserPrefs prefsOf(String userId, Collection<String> squadIds) {
        Map<String, UserAcompanhamentoPref> byId = new HashMap<>();
        for (UserAcompanhamentoPref p : prefRepository.findByUserId(userId)) byId.put(p.getSquadId(), p);
        List<SquadPref> out = new ArrayList<>();
        for (String id : squadIds) {
            UserAcompanhamentoPref p = byId.get(id);
            out.add(p == null ? new SquadPref(id, true, true) : new SquadPref(id, p.isHoursDigest(), p.isRiskAlert()));
        }
        boolean consolidate = settingRepository.findById(userId).map(UserAcompanhamentoSetting::isConsolidate).orElse(false);
        return new UserPrefs(consolidate, out);
    }

    /**
     * Grava as escolhas. Só squads em {@code allowedSquadIds} (as que a pessoa lidera) são aceitas; as outras são
     * ignoradas. {@code consolidate == null} não muda o ajuste geral.
     */
    @Transactional
    public UserPrefs save(String userId, Boolean consolidate, List<SquadPref> changes, Collection<String> allowedSquadIds) {
        LocalDateTime now = LocalDateTime.now();
        if (consolidate != null) {
            UserAcompanhamentoSetting s = settingRepository.findById(userId)
                    .orElseGet(() -> UserAcompanhamentoSetting.builder().userId(userId).build());
            s.setConsolidate(consolidate);
            s.setUpdatedAt(now);
            settingRepository.save(s);
        }
        if (changes != null && !changes.isEmpty()) {
            Map<String, UserAcompanhamentoPref> existing = new HashMap<>();
            for (UserAcompanhamentoPref p : prefRepository.findByUserId(userId)) existing.put(p.getSquadId(), p);
            Set<String> allowed = new LinkedHashSet<>(allowedSquadIds);
            for (SquadPref c : changes) {
                if (c == null || c.squadId() == null || !allowed.contains(c.squadId())) continue;
                UserAcompanhamentoPref p = existing.get(c.squadId());
                if (p == null) {
                    p = UserAcompanhamentoPref.builder().userId(userId).squadId(c.squadId()).build();
                    existing.put(c.squadId(), p);
                }
                p.setHoursDigest(c.hoursDigest());
                p.setRiskAlert(c.riskAlert());
                p.setUpdatedAt(now);
                prefRepository.save(p);
            }
        }
        return prefsOf(userId, allowedSquadIds);
    }

    /** Das pessoas dadas, quem quer o aviso diário de horas desta squad no sino. */
    @Transactional(readOnly = true)
    public Set<String> wantingHours(String squadId, Collection<String> userIds) {
        return want(squadId, userIds, true);
    }

    /** Das pessoas dadas, quem quer o aviso de entregas com dono único desta squad no sino. */
    @Transactional(readOnly = true)
    public Set<String> wantingRisk(String squadId, Collection<String> userIds) {
        return want(squadId, userIds, false);
    }

    private Set<String> want(String squadId, Collection<String> userIds, boolean hours) {
        Set<String> out = new LinkedHashSet<>(userIds);
        if (out.isEmpty()) return out;
        for (UserAcompanhamentoPref p : prefRepository.findBySquadIdAndUserIdIn(squadId, out)) {
            if (hours ? !p.isHoursDigest() : !p.isRiskAlert()) out.remove(p.getUserId());
        }
        return out;
    }

    /** Das pessoas dadas, quem prefere um aviso de horas só por dia, com todas as squads. */
    @Transactional(readOnly = true)
    public Set<String> consolidating(Collection<String> userIds) {
        Set<String> out = new LinkedHashSet<>();
        if (userIds.isEmpty()) return out;
        for (UserAcompanhamentoSetting s : settingRepository.findByUserIdIn(userIds)) {
            if (s.isConsolidate()) out.add(s.getUserId());
        }
        return out;
    }
}
