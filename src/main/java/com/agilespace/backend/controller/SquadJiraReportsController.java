package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadJiraReportsService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Relatórios ágeis do Jira da squad (só leitura). Qualquer membro da squad lê, como nas demais métricas; a regra de
 * acesso é a mesma de {@code GET /api/squads/{id}/rollup}. {@code refresh=true} ignora o resultado guardado em memória.
 */
@RestController
@RequestMapping("/api/squads/{squadId}/jira-reports")
@RequiredArgsConstructor
public class SquadJiraReportsController {

    private final SquadJiraReportsService reports;
    private final SquadAccessService squadAccessService;

    private String user(String squadId, HttpServletRequest request) {
        squadAccessService.requireSquadReadAccess(squadId, request);
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }

    @GetMapping("/sprints")
    public Map<String, Object> sprints(@PathVariable String squadId,
                                       @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.sprints(squadId, user(squadId, request), refresh);
    }

    @GetMapping("/epics")
    public Map<String, Object> epics(@PathVariable String squadId,
                                     @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.epics(squadId, user(squadId, request), refresh);
    }

    @GetMapping("/versions")
    public Map<String, Object> versions(@PathVariable String squadId,
                                        @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.versions(squadId, user(squadId, request), refresh);
    }

    /** Burndown e Burnup da sprint. */
    @GetMapping("/sprint-progress")
    public Map<String, Object> sprintProgress(@PathVariable String squadId, @RequestParam long sprintId,
                                              @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.sprintProgress(squadId, user(squadId, request), sprintId, refresh);
    }

    @GetMapping("/sprint-report")
    public Map<String, Object> sprintReport(@PathVariable String squadId, @RequestParam long sprintId,
                                            @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.sprintReport(squadId, user(squadId, request), sprintId, refresh);
    }

    @GetMapping("/velocity")
    public Map<String, Object> velocity(@PathVariable String squadId,
                                        @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.velocity(squadId, user(squadId, request), refresh);
    }

    @GetMapping("/sprint-comparison")
    public Map<String, Object> sprintComparison(@PathVariable String squadId,
                                                @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.sprintComparison(squadId, user(squadId, request), refresh);
    }

    @GetMapping("/cumulative-flow")
    public Map<String, Object> cumulativeFlow(@PathVariable String squadId, @RequestParam(required = false) Integer days,
                                              @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.cumulativeFlow(squadId, user(squadId, request), days, refresh);
    }

    @GetMapping("/control-chart")
    public Map<String, Object> controlChart(@PathVariable String squadId, @RequestParam(required = false) Integer days,
                                            @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.controlChart(squadId, user(squadId, request), days, refresh);
    }

    /** Relatório de épico e Burndown de épico. */
    @GetMapping("/epic")
    public Map<String, Object> epic(@PathVariable String squadId, @RequestParam String epicKey,
                                    @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.epicReport(squadId, user(squadId, request), epicKey, refresh);
    }

    /** Relatório de versão e Release Burndown. */
    @GetMapping("/version")
    public Map<String, Object> version(@PathVariable String squadId, @RequestParam long versionId,
                                       @RequestParam(defaultValue = "false") boolean refresh, HttpServletRequest request) {
        return reports.versionReport(squadId, user(squadId, request), versionId, refresh);
    }
}
