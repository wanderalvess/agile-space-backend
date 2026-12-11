package com.agilespace.backend.controller;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.AcompanhamentoDto;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MembershipService;
import com.agilespace.backend.service.SquadHoursService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Painel Acompanhamento: horas lançadas no Jira por pessoa e dia útil, nas squads em que quem chama tem liderança
 * (vínculo com {@code is_leadership}, direto ou por tribo/segmento). A lista de squads vem SEMPRE dos vínculos da
 * pessoa logada, nunca de parâmetro, e só entra gente do cadastro da squad. Quem não lidera nenhuma squad recebe lista
 * vazia (a tela mostra o aviso). Ver docs/acompanhamento-api.md.
 */
@RestController
@RequestMapping("/api/me")
@RequiredArgsConstructor
public class AcompanhamentoController {

    private final UserRepository userRepository;
    private final MembershipService membershipService;
    private final SquadHoursService squadHoursService;

    @GetMapping("/acompanhamento")
    public ResponseEntity<AcompanhamentoDto> acompanhamento(@RequestParam(name = "dias", defaultValue = "5") int dias,
                                                            @RequestParam(name = "atualizar", defaultValue = "false") boolean atualizar,
                                                            HttpServletRequest request) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (!(attr instanceof String userId) || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
        List<MembershipDto> memberships = membershipService.membershipsOf(user);
        Set<String> led = new LinkedHashSet<>();
        for (MembershipDto m : memberships) {
            if (m.leadership() && m.projectId() != null && !m.projectId().isBlank()) led.add(m.projectId());
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(atualizar ? squadHoursService.overviewForced(led, userId, dias) : squadHoursService.overview(led, userId, dias));
    }
}
