package com.agilespace.backend.controller;

import com.agilespace.backend.dto.SurveyDtos.*;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.CeremonyCaller;
import com.agilespace.backend.service.SurveyService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Pesquisas: criar, gerenciar e ver o relatório (login). Responder sem login: {@link PublicSurveyController}. */
@RestController
@RequestMapping("/api/surveys")
@RequiredArgsConstructor
public class SurveyController {

    private final SurveyService service;

    private static CeremonyCaller caller(HttpServletRequest request) {
        return new CeremonyCaller(
                (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID),
                (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE));
    }

    @GetMapping
    public List<SurveyView> mine(HttpServletRequest request) {
        return service.listMine(caller(request));
    }

    @PostMapping
    public ResponseEntity<SurveyView> create(@RequestBody SurveyInput body, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body, caller(request)));
    }

    @GetMapping("/{id}")
    public SurveyView get(@PathVariable String id, HttpServletRequest request) {
        return service.get(id, caller(request));
    }

    @PutMapping("/{id}")
    public SurveyView update(@PathVariable String id, @RequestBody SurveyInput body, HttpServletRequest request) {
        return service.update(id, body, caller(request));
    }

    @PostMapping("/{id}/close")
    public SurveyView close(@PathVariable String id, HttpServletRequest request) {
        return service.close(id, caller(request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, HttpServletRequest request) {
        service.delete(id, caller(request));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/report")
    public Report report(@PathVariable String id, HttpServletRequest request) {
        return service.report(id, caller(request));
    }

    /** Resposta de pesquisa confidencial ou identificada (a anônima usa o endpoint público). */
    @PostMapping("/{id}/responses")
    public ResponseEntity<Void> respond(@PathVariable String id, @RequestBody SubmitInput body, HttpServletRequest request) {
        service.submitAuthenticated(id, body, caller(request));
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
