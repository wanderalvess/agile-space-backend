package com.agilespace.backend.service;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Quem chama e que squads lidera, para os endpoints de avisos do painel Acompanhamento. Liderança vem dos vínculos de
 * quem chama (nunca de parâmetro). Administrador sem liderança não tem avisos para configurar: eles são de quem lidera.
 */
@Component
@RequiredArgsConstructor
public class AcompanhamentoAccess {

    private final UserRepository userRepository;
    private final MembershipService membershipService;

    public User currentUser(HttpServletRequest request) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (!(attr instanceof String userId) || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada");
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
    }

    /** Squads em que a pessoa tem papel de liderança (vínculo com {@code leadership}); o id do vínculo é o da squad. */
    public Set<String> leadSquadIds(User user) {
        Set<String> led = new LinkedHashSet<>();
        for (MembershipDto m : membershipService.membershipsOf(user)) {
            if (m.leadership() && m.projectId() != null && !m.projectId().isBlank()) led.add(m.projectId());
        }
        return led;
    }
}
