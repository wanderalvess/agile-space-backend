package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserUiPreference;
import com.agilespace.backend.repository.UserUiPreferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Set;

/**
 * Preferências de tela por pessoa, guardadas no servidor para valerem em qualquer navegador. Só as chaves listadas
 * em {@link #KEYS} são aceitas, e o valor é um JSON de até {@link #MAX_CHARS} caracteres.
 */
@Service
@RequiredArgsConstructor
public class UserUiPreferenceService {

    /** Painéis que a pessoa escolheu ver no Resumo da squad. */
    public static final String SQUAD_SUMMARY_PANELS = "squad-resumo-paineis";
    /** Cartões do "Meu painel" (aba Resumo): ids na ordem em que a pessoa quer ver. */
    public static final String SQUAD_SUMMARY_CARDS = "squad-resumo-cartoes";
    /** Metas dos cartões por squad ({"SQUAD": {"cartao": {"valor": n, "dono": "nome"}}}); só a liderança as vê no cartão. */
    public static final String SQUAD_SUMMARY_GOALS = "squad-resumo-metas";
    /** Último ano cuja janela "Obrigado por ..." a pessoa já viu (ela abre sozinha uma vez só). */
    public static final String YEAR_REVIEW_SEEN = "retrospectiva-ano-vista";
    static final Set<String> KEYS = Set.of(SQUAD_SUMMARY_PANELS, SQUAD_SUMMARY_CARDS, SQUAD_SUMMARY_GOALS, YEAR_REVIEW_SEEN);
    static final int MAX_CHARS = 4_000;

    private final UserUiPreferenceRepository repository;
    private final ObjectMapper mapper = new ObjectMapper();

    /** Valor guardado, ou {@code null} quando a pessoa ainda não escolheu (a tela usa o padrão). */
    @Transactional(readOnly = true)
    public JsonNode get(String userId, String key) {
        requireKey(key);
        return repository.findById(new UserUiPreference.Key(userId, key)).map(p -> {
            try {
                return mapper.readTree(p.getPrefValue());
            } catch (Exception e) {
                return null;
            }
        }).orElse(null);
    }

    @Transactional
    public JsonNode put(String userId, String key, JsonNode value) {
        requireKey(key);
        if (value == null || value.isNull() || value.isMissingNode()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Envie o valor da preferência.");
        }
        String json = value.toString();
        if (json.length() > MAX_CHARS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Preferência grande demais.");
        }
        repository.save(UserUiPreference.builder().userId(userId).prefKey(key).prefValue(json).updatedAt(Instant.now()).build());
        return value;
    }

    private static void requireKey(String key) {
        if (key == null || !KEYS.contains(key)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Preferência desconhecida.");
        }
    }
}
