package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MeuTrabalhoImportService;
import com.agilespace.backend.service.MeuTrabalhoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.io.IOException;

import java.time.LocalDate;

/** "Meu trabalho no Jira" da pessoa logada: cada um só lê e escreve o que é seu. */
@RestController
@RequestMapping("/api/me/meu-trabalho")
@RequiredArgsConstructor
public class MeuTrabalhoController {

    private final MeuTrabalhoService service;
    private final MeuTrabalhoImportService importService;

    @GetMapping
    public ResponseEntity<MeuTrabalhoService.Resultado> list(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate,
            HttpServletRequest request) {
        return noStore(service.listar(userId(request), de, ate));
    }

    @PutMapping("/{chave}")
    public ResponseEntity<MeuTrabalhoService.Nota> save(@PathVariable String chave, @RequestBody MeuTrabalhoService.NotaRequest body,
                                                        HttpServletRequest request) {
        return noStore(service.salvarNota(userId(request), chave, body));
    }

    // ------------------------------------------------ trabalho fora do Jira (MEU-n)

    @PostMapping("/manuais")
    public ResponseEntity<MeuTrabalhoService.Item> criarManual(@RequestBody MeuTrabalhoService.ManualRequest body, HttpServletRequest request) {
        return noStore(service.criarManual(userId(request), body));
    }

    @PutMapping("/manuais/{chave}")
    public ResponseEntity<MeuTrabalhoService.Item> alterarManual(@PathVariable String chave, @RequestBody MeuTrabalhoService.ManualRequest body,
                                                                 HttpServletRequest request) {
        return noStore(service.alterarManual(userId(request), chave, body));
    }

    @DeleteMapping("/manuais/{chave}")
    public ResponseEntity<Void> excluirManual(@PathVariable String chave, HttpServletRequest request) {
        service.excluirManual(userId(request), chave);
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------ importar de planilha

    /** Lê a planilha e diz o que achou no Jira; não grava nada. */
    @PostMapping(value = "/importar/conferir", consumes = "multipart/form-data")
    public ResponseEntity<MeuTrabalhoImportService.Conferencia> conferir(@RequestPart("file") MultipartFile file, HttpServletRequest request) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Não consegui ler o arquivo enviado.");
        }
        return noStore(importService.conferir(userId(request), file.getOriginalFilename(), bytes));
    }

    /** Para vincular uma linha não encontrada: confere se a issue digitada existe. */
    @GetMapping("/importar/issue/{chave}")
    public ResponseEntity<MeuTrabalhoImportService.IssueResumo> issue(@PathVariable String chave, HttpServletRequest request) {
        return noStore(importService.issue(userId(request), chave));
    }

    @PostMapping("/importar/aplicar")
    public ResponseEntity<MeuTrabalhoImportService.Aplicado> aplicar(@RequestBody MeuTrabalhoImportService.AplicarRequest body, HttpServletRequest request) {
        return noStore(importService.aplicar(userId(request), body));
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
