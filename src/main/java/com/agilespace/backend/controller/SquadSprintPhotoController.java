package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadService;
import com.agilespace.backend.service.SquadSprintPhotoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Fotos da sprint (primeiro e último dia) e a comparação entre elas. Qualquer membro da squad lê; as fotos são tiradas
 * pelo sync do Jira, aqui só se lê.
 */
@RestController
@RequestMapping("/api/squads/{squadId}/sprint-photos")
@RequiredArgsConstructor
public class SquadSprintPhotoController {

    private final SquadSprintPhotoService photos;
    private final SquadService squadService;
    private final SquadAccessService access;

    @GetMapping
    public List<SquadSprintPhotoService.SprintEntry> list(@PathVariable String squadId, HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        return photos.sprints(squadId, activeSprintId(squadId));
    }

    /** Várias sprints lado a lado: quanto o escopo mexeu depois do início, sprint a sprint. */
    @GetMapping("/historico")
    public List<SquadSprintPhotoService.SprintChange> history(@PathVariable String squadId, HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        String active = activeSprintId(squadId);
        return photos.history(squadId, active, active == null ? null : squadService.getIssues(squadId, active));
    }

    @GetMapping("/{sprintId}")
    public SquadSprintPhotoService.Comparison compare(@PathVariable String squadId, @PathVariable String sprintId,
                                                      HttpServletRequest request) {
        access.requireSquadReadAccess(squadId, request);
        boolean active = sprintId.equals(activeSprintId(squadId));
        return photos.compare(squadId, sprintId, active, active ? squadService.getIssues(squadId, sprintId) : null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Esta sprint ainda não tem foto do início."));
    }

    private String activeSprintId(String squadId) {
        return squadService.getSquad(squadId).map(Squad::getActiveSprintId).orElse(null);
    }
}
