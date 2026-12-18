package com.agilespace.backend.service;

/**
 * Algo que o cockpit lê mudou numa squad fora da sincronização com o Jira (horas lidas do Jira, capacidade ou papel de
 * uma pessoa): quem guarda leituras da squad (o cache curto do cockpit) esquece o que tinha.
 */
public record SquadDadosMudaram(String squadId) {}
