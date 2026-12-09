package com.agilespace.backend.controller;

import com.agilespace.backend.dto.SurveyDtos.PublicView;
import com.agilespace.backend.dto.SurveyDtos.SubmitInput;
import com.agilespace.backend.service.SurveyService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Responder pesquisa anônima sem login (isento de JWT pelo prefixo {@code /api/public}). Por isso este controller NÃO lê
 * a identidade da requisição: a resposta anônima nunca sabe quem enviou. Corpo limitado por SurveyRequestSizeFilter e
 * envio limitado por IP em RateLimitFilter.
 */
@RestController
@RequestMapping("/api/public/surveys")
@RequiredArgsConstructor
public class PublicSurveyController {

    private final SurveyService service;

    @GetMapping("/{id}")
    public PublicView view(@PathVariable String id) {
        return service.publicView(id);
    }

    @PostMapping("/{id}/responses")
    public ResponseEntity<Void> respond(@PathVariable String id, @RequestBody SubmitInput body) {
        service.submitAnonymous(id, body);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
