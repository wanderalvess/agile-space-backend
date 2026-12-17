package com.agilespace.backend.massa;

import com.agilespace.backend.massa.MassaModelo.Aviso;
import com.agilespace.backend.massa.MassaModelo.ChaveEstrangeira;
import com.agilespace.backend.massa.MassaModelo.Coluna;
import com.agilespace.backend.massa.MassaModelo.Tabela;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lê a estrutura das tabelas a partir do que a pessoa cola: o DDL do Oracle (CREATE TABLE, ALTER TABLE ... ADD
 * CONSTRAINT, COMMENT ON COLUMN, como sai do DBMS_METADATA.GET_DDL ou do SQL Developer) ou o resultado da consulta ao
 * dicionário (colunas TABLE_NAME, COLUMN_NAME, DATA_TYPE...). Nada é executado: é só leitura de texto.
 */
public final class DdlParser {

    private DdlParser() {}

    public record Resultado(List<Tabela> tabelas, List<Aviso> avisos) {}

    private static final String NOME = "(?:\"[^\"]+\"|[A-Za-z][\\w$#]*)";
    private static final String NOME_QUALIFICADO = NOME + "(?:\\s*\\.\\s*" + NOME + ")?";
    private static final Pattern CREATE = Pattern.compile(
            "\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:GLOBAL\\s+TEMPORARY\\s+|PRIVATE\\s+TEMPORARY\\s+)?TABLE\\s+(" + NOME_QUALIFICADO + ")\\s*\\(",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ALTER_ADD = Pattern.compile(
            "\\bALTER\\s+TABLE\\s+(" + NOME_QUALIFICADO + ")\\s+ADD\\s*\\(?\\s*(?:CONSTRAINT\\s+" + NOME + "\\s+)?"
                    + "(PRIMARY\\s+KEY|FOREIGN\\s+KEY)\\s*\\(([^)]*)\\)(?:\\s*REFERENCES\\s+(" + NOME_QUALIFICADO + ")\\s*\\(([^)]*)\\))?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ALTER_NOT_NULL = Pattern.compile(
            "\\bALTER\\s+TABLE\\s+(" + NOME_QUALIFICADO + ")\\s+MODIFY\\s*\\(?\\s*(" + NOME + ")\\s+(?:CONSTRAINT\\s+" + NOME + "\\s+)?NOT\\s+NULL",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ALTER_CHECK = Pattern.compile(
            "\\bALTER\\s+TABLE\\s+(" + NOME_QUALIFICADO + ")\\s+ADD\\s*\\(?\\s*(?:CONSTRAINT\\s+" + NOME + "\\s+)?(CHECK)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CHECK_IN = Pattern.compile(
            "\\bCHECK\\s*\\(\\s*(" + NOME + ")\\s+IN\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LITERAL = Pattern.compile("'((?:[^']|'')*)'|(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern COMMENT = Pattern.compile(
            "\\bCOMMENT\\s+ON\\s+COLUMN\\s+(" + NOME_QUALIFICADO + "(?:\\s*\\.\\s*" + NOME + ")?)\\s+IS\\s+'((?:[^']|'')*)'",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COLUNA = Pattern.compile("^(" + NOME + ")\\s+(.+)$", Pattern.DOTALL);
    private static final Pattern TIPO = Pattern.compile(
            "^([A-Za-z_][A-Za-z0-9_]*(?:\\s+(?:VARYING|PRECISION|RAW))?)\\s*(?:\\(\\s*([^)]*)\\))?(.*)$", Pattern.DOTALL);
    private static final Pattern DEFAULT = Pattern.compile(
            "\\bDEFAULT\\s+(?:ON\\s+NULL\\s+)?('(?:[^']|'')*'|[A-Za-z_][\\w.$#]*\\s*\\([^)]*\\)|[^\\s,]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_NULL = Pattern.compile("\\bNOT\\s+NULL\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_PK = Pattern.compile("\\bPRIMARY\\s+KEY\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_FK = Pattern.compile(
            "\\bREFERENCES\\s+(" + NOME_QUALIFICADO + ")\\s*(?:\\(([^)]*)\\))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONSTRAINT_PK = Pattern.compile("\\bPRIMARY\\s+KEY\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONSTRAINT_FK = Pattern.compile(
            "\\bFOREIGN\\s+KEY\\s*\\(([^)]*)\\)\\s*REFERENCES\\s+(" + NOME_QUALIFICADO + ")\\s*(?:\\(([^)]*)\\))?", Pattern.CASE_INSENSITIVE);

    /** Monta as tabelas enquanto o texto é lido. */
    private static final class Montagem {
        final String nome;
        final List<Coluna> colunas = new ArrayList<>();
        final List<String> pk = new ArrayList<>();
        final List<ChaveEstrangeira> fks = new ArrayList<>();
        final Set<String> obrigatoriasDepois = new HashSet<>();
        final Map<String, String> comentarios = new HashMap<>();
        final Map<String, List<String>> permitidos = new HashMap<>();

        Montagem(String nome) { this.nome = nome; }

        Tabela tabela() {
            List<Coluna> cols = new ArrayList<>();
            for (Coluna c : colunas) {
                boolean obrig = c.obrigatoria() || obrigatoriasDepois.contains(c.nome()) || pk.contains(c.nome());
                String com = comentarios.getOrDefault(c.nome(), c.comentario());
                List<String> perm = permitidos.getOrDefault(c.nome(), c.permitidos());
                cols.add(new Coluna(c.nome(), c.tipo(), c.tamanho(), c.precisao(), c.escala(), obrig, c.padrao(), com, perm));
            }
            return new Tabela(nome, List.copyOf(cols), List.copyOf(pk), List.copyOf(fks));
        }
    }

    public static Resultado ler(String texto) {
        if (texto == null || texto.isBlank()) return new Resultado(List.of(), List.of(new Aviso(null, null, "Cole o DDL das tabelas.")));
        String primeira = texto.strip().lines().findFirst().orElse("").toUpperCase(Locale.ROOT);
        if (primeira.contains("TABLE_NAME") && primeira.contains("COLUMN_NAME")) return lerTabular(texto);
        return lerDdl(texto);
    }

    // ------------------------------------------------------------------ DDL

    private static Resultado lerDdl(String original) {
        String texto = semComentarios(original);
        Map<String, Montagem> tabelas = new LinkedHashMap<>();
        List<Aviso> avisos = new ArrayList<>();

        Matcher m = CREATE.matcher(texto);
        while (m.find()) {
            String nome = nomeSimples(m.group(1));
            int abre = m.end() - 1;
            int fecha = fechamento(texto, abre);
            if (fecha < 0) {
                avisos.add(new Aviso(nome, null, "O CREATE TABLE de " + nome + " não fecha o parêntese: a tabela foi ignorada."));
                continue;
            }
            Montagem t = tabelas.computeIfAbsent(nome, Montagem::new);
            for (String item : dividir(texto.substring(abre + 1, fecha))) lerItem(t, item.strip(), avisos);
            m.region(fecha, texto.length());
        }

        Matcher a = ALTER_ADD.matcher(texto);
        while (a.find()) {
            Montagem t = tabelas.get(nomeSimples(a.group(1)));
            if (t == null) continue;
            List<String> cols = nomes(a.group(3));
            if (a.group(2).toUpperCase(Locale.ROOT).startsWith("PRIMARY")) {
                definirPk(t, cols);
            } else if (a.group(4) != null) {
                adicionarFk(t, cols, nomeSimples(a.group(4)), a.group(5) == null ? List.of() : nomes(a.group(5)));
            }
        }
        Matcher ck = ALTER_CHECK.matcher(texto);
        while (ck.find()) {
            Montagem t = tabelas.get(nomeSimples(ck.group(1)));
            if (t != null) lerCheck(t, texto.substring(ck.start(2), Math.min(texto.length(), ck.start(2) + 4000)));
        }
        Matcher nn = ALTER_NOT_NULL.matcher(texto);
        while (nn.find()) {
            Montagem t = tabelas.get(nomeSimples(nn.group(1)));
            if (t != null) t.obrigatoriasDepois.add(nomeSimples(nn.group(2)));
        }
        Matcher c = COMMENT.matcher(texto);
        while (c.find()) {
            List<String> partes = partes(c.group(1));
            if (partes.size() < 2) continue;
            Montagem t = tabelas.get(partes.get(partes.size() - 2));
            if (t != null) t.comentarios.put(partes.get(partes.size() - 1), c.group(2).replace("''", "'"));
        }

        List<Tabela> out = new ArrayList<>();
        for (Montagem t : tabelas.values()) {
            if (t.colunas.isEmpty()) {
                avisos.add(new Aviso(t.nome, null, "Nenhuma coluna encontrada em " + t.nome + "."));
                continue;
            }
            out.add(t.tabela());
        }
        if (out.isEmpty() && avisos.isEmpty()) {
            avisos.add(new Aviso(null, null, "Nenhum CREATE TABLE encontrado. Cole o DDL das tabelas ou o resultado da consulta ao dicionário."));
        }
        completarReferencias(out);
        return new Resultado(List.copyOf(out), List.copyOf(avisos));
    }

    private static void lerItem(Montagem t, String item, List<Aviso> avisos) {
        if (item.isEmpty()) return;
        String upper = item.toUpperCase(Locale.ROOT);
        if (upper.startsWith("CONSTRAINT") || upper.startsWith("PRIMARY") || upper.startsWith("FOREIGN")
                || upper.startsWith("UNIQUE") || upper.startsWith("CHECK") || upper.startsWith("SUPPLEMENTAL")
                || upper.startsWith("PERIOD")) {
            Matcher pk = CONSTRAINT_PK.matcher(item);
            if (pk.find() && !upper.contains("FOREIGN")) definirPk(t, nomes(pk.group(1)));
            Matcher fk = CONSTRAINT_FK.matcher(item);
            if (fk.find()) adicionarFk(t, nomes(fk.group(1)), nomeSimples(fk.group(2)), fk.group(3) == null ? List.of() : nomes(fk.group(3)));
            lerCheck(t, item);
            return;
        }
        Matcher col = COLUNA.matcher(item);
        if (!col.find()) {
            avisos.add(new Aviso(t.nome, null, "Trecho não entendido em " + t.nome + ": " + resumo(item)));
            return;
        }
        String nome = nomeSimples(col.group(1));
        Matcher tipo = TIPO.matcher(col.group(2).strip());
        if (!tipo.find()) {
            avisos.add(new Aviso(t.nome, nome, "Tipo não entendido na coluna " + nome + "."));
            return;
        }
        String nomeTipo = tipo.group(1).toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (nomeTipo.equals("DOUBLE PRECISION")) nomeTipo = "DOUBLE";
        if (nomeTipo.startsWith("CHARACTER VARYING")) nomeTipo = "VARCHAR2";
        if (nomeTipo.equals("CHARACTER")) nomeTipo = "CHAR";
        String args = tipo.group(2);
        String resto = tipo.group(3) == null ? "" : tipo.group(3);

        Integer tamanho = null, precisao = null, escala = null;
        if (args != null && !args.isBlank()) {
            String[] p = args.split(",");
            Integer a0 = inteiro(p[0]);
            Integer a1 = p.length > 1 ? inteiro(p[1]) : null;
            if (nomeTipo.equals("NUMBER") || nomeTipo.equals("DECIMAL") || nomeTipo.equals("NUMERIC") || nomeTipo.equals("FLOAT")) {
                precisao = nomeTipo.equals("FLOAT") ? null : a0;
                escala = a1 != null ? a1 : (a0 != null && !nomeTipo.equals("FLOAT") ? 0 : null);
                if (a0 == null && p[0].strip().equals("*")) escala = a1;
            } else if (!nomeTipo.equals("TIMESTAMP")) {
                tamanho = a0;
            }
        } else if (nomeTipo.equals("CHAR") || nomeTipo.equals("NCHAR")) {
            tamanho = 1;
        }

        String padrao = null;
        String semDefault = resto;
        Matcher d = DEFAULT.matcher(resto);
        if (d.find()) {
            padrao = d.group(1).strip();
            semDefault = resto.substring(0, d.start()) + resto.substring(d.end());
        }
        boolean obrig = NOT_NULL.matcher(semDefault).find();
        if (INLINE_PK.matcher(semDefault).find()) definirPk(t, List.of(nome));
        Matcher fk = INLINE_FK.matcher(semDefault);
        if (fk.find()) adicionarFk(t, List.of(nome), nomeSimples(fk.group(1)), fk.group(2) == null ? List.of() : nomes(fk.group(2)));

        lerCheck(t, semDefault);
        t.colunas.add(new Coluna(nome, nomeTipo, tamanho, precisao, escala, obrig, padrao, null, List.of()));
    }

    /** CHECK (COL IN ('F','J')): guarda os valores permitidos para a massa respeitar a regra. */
    private static void lerCheck(Montagem t, String trecho) {
        Matcher m = CHECK_IN.matcher(trecho);
        while (m.find()) {
            List<String> vals = new ArrayList<>();
            Matcher l = LITERAL.matcher(m.group(2));
            while (l.find()) vals.add(l.group(1) != null ? l.group(1).replace("''", "'") : l.group(2));
            if (!vals.isEmpty()) t.permitidos.put(nomeSimples(m.group(1)), List.copyOf(vals));
        }
    }

    private static void definirPk(Montagem t, List<String> cols) {
        if (cols.isEmpty()) return;
        t.pk.clear();
        t.pk.addAll(cols);
    }

    private static void adicionarFk(Montagem t, List<String> cols, String ref, List<String> colsRef) {
        if (cols.isEmpty()) return;
        for (ChaveEstrangeira e : t.fks) if (e.colunas().equals(cols) && e.tabelaRef().equals(ref)) return;
        t.fks.add(new ChaveEstrangeira(List.copyOf(cols), ref, List.copyOf(colsRef)));
    }

    /** FK sem colunas de destino ("REFERENCES PCCLIENT") aponta para a chave primária da tabela citada. */
    private static void completarReferencias(List<Tabela> tabelas) {
        Map<String, Tabela> porNome = new HashMap<>();
        for (Tabela t : tabelas) porNome.put(t.nome(), t);
        for (int i = 0; i < tabelas.size(); i++) {
            Tabela t = tabelas.get(i);
            boolean mudou = false;
            List<ChaveEstrangeira> fks = new ArrayList<>();
            for (ChaveEstrangeira fk : t.chavesEstrangeiras()) {
                Tabela ref = porNome.get(fk.tabelaRef());
                if (fk.colunasRef().isEmpty() && ref != null && ref.chavePrimaria().size() == fk.colunas().size()) {
                    fks.add(new ChaveEstrangeira(fk.colunas(), fk.tabelaRef(), ref.chavePrimaria()));
                    mudou = true;
                } else {
                    fks.add(fk);
                }
            }
            if (mudou) tabelas.set(i, new Tabela(t.nome(), t.colunas(), t.chavePrimaria(), List.copyOf(fks)));
        }
    }

    // ------------------------------------------------------------------ consulta ao dicionário (linhas)

    private static Resultado lerTabular(String texto) {
        List<String> linhas = texto.strip().lines().filter(l -> !l.isBlank()).toList();
        String cab = linhas.get(0);
        String sep = cab.contains("\t") ? "\t" : cab.contains(";") ? ";" : cab.contains("|") ? "\\|" : ",";
        String[] h = cab.split(sep, -1);
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < h.length; i++) idx.put(limpar(h[i]).toUpperCase(Locale.ROOT), i);
        List<Aviso> avisos = new ArrayList<>();
        Map<String, Montagem> tabelas = new LinkedHashMap<>();
        Map<String, Map<String, String>> fkTexto = new LinkedHashMap<>();
        for (int n = 1; n < linhas.size(); n++) {
            String[] v = linhas.get(n).split(sep, -1);
            String tabela = campo(v, idx, "TABLE_NAME");
            String coluna = campo(v, idx, "COLUMN_NAME");
            String tipo = campo(v, idx, "DATA_TYPE");
            if (tabela == null || coluna == null || tipo == null) {
                avisos.add(new Aviso(null, null, "Linha " + (n + 1) + " sem TABLE_NAME, COLUMN_NAME ou DATA_TYPE: ignorada."));
                continue;
            }
            tabela = tabela.toUpperCase(Locale.ROOT);
            coluna = coluna.toUpperCase(Locale.ROOT);
            String nomeTipo = tipo.toUpperCase(Locale.ROOT).replaceAll("\\(.*", "").strip();
            boolean num = nomeTipo.equals("NUMBER") || nomeTipo.equals("FLOAT");
            Integer tamanho = num || nomeTipo.equals("DATE") || nomeTipo.startsWith("TIMESTAMP") ? null : inteiro(campo(v, idx, "CHAR_LENGTH", "DATA_LENGTH"));
            Integer precisao = num ? inteiro(campo(v, idx, "DATA_PRECISION")) : null;
            Integer escala = num ? inteiro(campo(v, idx, "DATA_SCALE")) : null;
            String nullable = campo(v, idx, "NULLABLE");
            boolean obrig = nullable != null && nullable.toUpperCase(Locale.ROOT).startsWith("N");
            String padrao = campo(v, idx, "DATA_DEFAULT");
            String com = campo(v, idx, "COMMENTS");
            Montagem t = tabelas.computeIfAbsent(tabela, Montagem::new);
            t.colunas.add(new Coluna(coluna, nomeTipo.startsWith("TIMESTAMP") ? "TIMESTAMP" : nomeTipo, tamanho, precisao, escala, obrig, padrao, com, List.of()));
            String pk = campo(v, idx, "PK");
            if (pk != null && (pk.equalsIgnoreCase("S") || pk.equalsIgnoreCase("Y") || pk.equalsIgnoreCase("P") || pk.equals("1"))) t.pk.add(coluna);
            String fk = campo(v, idx, "FK");
            if (fk != null && fk.contains(".")) fkTexto.computeIfAbsent(tabela, k -> new LinkedHashMap<>()).put(coluna, fk.toUpperCase(Locale.ROOT));
        }
        for (var e : fkTexto.entrySet()) {
            Montagem t = tabelas.get(e.getKey());
            for (var f : e.getValue().entrySet()) {
                String[] p = f.getValue().split("\\.");
                adicionarFk(t, List.of(f.getKey()), p[p.length - 2].strip(), List.of(p[p.length - 1].strip()));
            }
        }
        List<Tabela> out = new ArrayList<>();
        for (Montagem t : tabelas.values()) out.add(t.tabela());
        if (out.isEmpty()) avisos.add(new Aviso(null, null, "Nenhuma coluna encontrada no resultado colado."));
        return new Resultado(List.copyOf(out), List.copyOf(avisos));
    }

    private static String campo(String[] v, Map<String, Integer> idx, String... nomes) {
        for (String n : nomes) {
            Integer i = idx.get(n);
            if (i == null || i >= v.length) continue;
            String s = limpar(v[i]);
            if (!s.isEmpty() && !s.equalsIgnoreCase("(null)") && !s.equalsIgnoreCase("null")) return s;
        }
        return null;
    }

    private static String limpar(String s) {
        String r = s.strip();
        if (r.length() >= 2 && r.startsWith("\"") && r.endsWith("\"")) r = r.substring(1, r.length() - 1).replace("\"\"", "\"");
        return r.strip();
    }

    // ------------------------------------------------------------------ texto

    /** Tira comentários -- e /* *\/ que estão fora de aspas. */
    static String semComentarios(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean simples = false, dupla = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char prox = i + 1 < s.length() ? s.charAt(i + 1) : 0;
            if (!simples && !dupla && c == '-' && prox == '-') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
                out.append('\n');
                continue;
            }
            if (!simples && !dupla && c == '/' && prox == '*') {
                int fim = s.indexOf("*/", i + 2);
                i = fim < 0 ? s.length() : fim + 1;
                out.append(' ');
                continue;
            }
            if (c == '\'' && !dupla) simples = !simples;
            else if (c == '"' && !simples) dupla = !dupla;
            out.append(c);
        }
        return out.toString();
    }

    /** Posição do ')' que fecha o '(' em {@code abre}, respeitando aspas; -1 se não fecha. */
    static int fechamento(String s, int abre) {
        int nivel = 0;
        boolean simples = false, dupla = false;
        for (int i = abre; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !dupla) simples = !simples;
            else if (c == '"' && !simples) dupla = !dupla;
            else if (!simples && !dupla) {
                if (c == '(') nivel++;
                else if (c == ')' && --nivel == 0) return i;
            }
        }
        return -1;
    }

    /** Divide pelos ',' de primeiro nível (fora de parênteses e aspas). */
    static List<String> dividir(String corpo) {
        List<String> out = new ArrayList<>();
        int nivel = 0, inicio = 0;
        boolean simples = false, dupla = false;
        for (int i = 0; i < corpo.length(); i++) {
            char c = corpo.charAt(i);
            if (c == '\'' && !dupla) simples = !simples;
            else if (c == '"' && !simples) dupla = !dupla;
            else if (!simples && !dupla) {
                if (c == '(') nivel++;
                else if (c == ')') nivel--;
                else if (c == ',' && nivel == 0) {
                    out.add(corpo.substring(inicio, i));
                    inicio = i + 1;
                }
            }
        }
        out.add(corpo.substring(inicio));
        return out;
    }

    /** "WINTHOR"."PCCLIENT" -> PCCLIENT; sem aspas vira maiúsculas, com aspas fica como está. */
    static String nomeSimples(String qualificado) {
        List<String> p = partes(qualificado);
        return p.isEmpty() ? "" : p.get(p.size() - 1);
    }

    private static List<String> partes(String qualificado) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile(NOME).matcher(qualificado);
        while (m.find()) {
            String n = m.group();
            out.add(n.startsWith("\"") ? n.substring(1, n.length() - 1) : n.toUpperCase(Locale.ROOT));
        }
        return out;
    }

    private static List<String> nomes(String lista) {
        List<String> out = new ArrayList<>();
        for (String p : lista.split(",")) {
            String n = nomeSimples(p.strip());
            if (!n.isEmpty()) out.add(n);
        }
        return out;
    }

    private static Integer inteiro(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("-?\\d+").matcher(s);
        return m.find() ? Integer.valueOf(m.group()) : null;
    }

    private static String resumo(String s) {
        String r = s.replaceAll("\\s+", " ").strip();
        return r.length() > 60 ? r.substring(0, 60) + "…" : r;
    }
}
