package com.agilespace.backend.massa;

import java.util.List;

/** Estrutura das tabelas lidas do DDL (ou da consulta ao dicionário do Oracle). Nomes sempre como o Oracle os guarda. */
public final class MassaModelo {

    private MassaModelo() {}

    /**
     * @param tipo       tipo do Oracle sem argumentos (VARCHAR2, NUMBER, DATE...)
     * @param tamanho    tamanho de texto (VARCHAR2(60) -> 60); null quando não se aplica
     * @param precisao   NUMBER(p,s): p; null = sem limite declarado
     * @param escala     NUMBER(p,s): s
     * @param padrao     expressão DEFAULT como está no DDL; null = sem padrão
     * @param permitidos valores de um CHECK (COL IN (...)); vazio = sem restrição conhecida
     */
    public record Coluna(String nome, String tipo, Integer tamanho, Integer precisao, Integer escala, boolean obrigatoria,
                         String padrao, String comentario, List<String> permitidos) {

        public boolean texto() {
            return switch (tipo) {
                case "VARCHAR2", "VARCHAR", "NVARCHAR2", "CHAR", "NCHAR", "CLOB", "NCLOB", "LONG" -> true;
                default -> false;
            };
        }

        public boolean numero() {
            return switch (tipo) {
                case "NUMBER", "INTEGER", "INT", "SMALLINT", "FLOAT", "DECIMAL", "NUMERIC", "BINARY_FLOAT",
                     "BINARY_DOUBLE", "DOUBLE", "REAL" -> true;
                default -> false;
            };
        }

        public boolean data() {
            return "DATE".equals(tipo) || "TIMESTAMP".equals(tipo);
        }

        /** BLOB, RAW, BFILE...: a ferramenta não gera conteúdo binário. */
        public boolean binario() {
            return !texto() && !numero() && !data();
        }

        /** Casas inteiras que cabem: NUMBER(6,2) -> 4; null = sem limite declarado. */
        public Integer digitosInteiros() {
            if (precisao == null) return switch (tipo) {
                case "INTEGER", "INT", "SMALLINT" -> 38;
                default -> null;
            };
            return Math.max(0, precisao - (escala == null ? 0 : escala));
        }

        public int casasDecimais() {
            return escala == null ? 0 : Math.max(0, escala);
        }
    }

    public record ChaveEstrangeira(List<String> colunas, String tabelaRef, List<String> colunasRef) {}

    public record Tabela(String nome, List<Coluna> colunas, List<String> chavePrimaria, List<ChaveEstrangeira> chavesEstrangeiras) {

        public Coluna coluna(String nome) {
            for (Coluna c : colunas) if (c.nome().equalsIgnoreCase(nome)) return c;
            return null;
        }

        public ChaveEstrangeira fkDa(String coluna) {
            for (ChaveEstrangeira fk : chavesEstrangeiras) {
                for (String c : fk.colunas()) if (c.equalsIgnoreCase(coluna)) return fk;
            }
            return null;
        }
    }

    /** Algo que a pessoa precisa revisar. {@code coluna} pode ser null (aviso da tabela ou do lote). */
    public record Aviso(String tabela, String coluna, String texto) {}
}
