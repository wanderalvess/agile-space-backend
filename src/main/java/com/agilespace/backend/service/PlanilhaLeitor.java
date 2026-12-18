package com.agilespace.backend.service;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Lê a primeira aba de uma planilha .xlsx (ou um .csv) como linhas de texto, sem biblioteca externa. Só o que a
 * importação do "Meu trabalho" precisa: valores das células (texto compartilhado, texto na célula, número), sem
 * fórmulas nem formatação. Protegido contra XML com entidades externas e contra arquivo compactado que explode.
 */
public final class PlanilhaLeitor {

    public static final int MAX_LINHAS = 5000;
    static final int MAX_COLUNAS = 60;
    static final long MAX_DESCOMPACTADO = 40L * 1024 * 1024;

    private PlanilhaLeitor() {}

    public static class PlanilhaInvalida extends RuntimeException {
        public PlanilhaInvalida(String msg) { super(msg); }
    }

    public static List<List<String>> ler(String nome, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new PlanilhaInvalida("O arquivo está vazio.");
        String n = nome == null ? "" : nome.toLowerCase();
        boolean zip = bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K';
        if (zip) return xlsx(bytes);
        if (n.endsWith(".xls")) throw new PlanilhaInvalida("Salve a planilha como .xlsx (Excel atual) ou .csv e envie de novo.");
        return csv(new String(bytes, StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- csv

    static List<List<String>> csv(String texto) {
        String t = texto.startsWith("﻿") ? texto.substring(1) : texto;
        String primeira = t.lines().findFirst().orElse("");
        char sep = contar(primeira, ';') >= contar(primeira, ',') ? ';' : ',';
        if (contar(primeira, '\t') > contar(primeira, sep)) sep = '\t';
        List<List<String>> out = new ArrayList<>();
        List<String> linha = new ArrayList<>();
        StringBuilder cel = new StringBuilder();
        boolean aspas = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (aspas) {
                if (c == '"' && i + 1 < t.length() && t.charAt(i + 1) == '"') { cel.append('"'); i++; }
                else if (c == '"') aspas = false;
                else cel.append(c);
            } else if (c == '"') aspas = true;
            else if (c == sep) { linha.add(cel.toString().trim()); cel.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') i++;
                linha.add(cel.toString().trim()); cel.setLength(0);
                out.add(linha); linha = new ArrayList<>();
                if (out.size() > MAX_LINHAS) throw muitasLinhas();
            } else cel.append(c);
        }
        if (cel.length() > 0 || !linha.isEmpty()) { linha.add(cel.toString().trim()); out.add(linha); }
        return out;
    }

    private static int contar(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
        return n;
    }

    // ---------------------------------------------------------------- xlsx

    static List<List<String>> xlsx(byte[] bytes) {
        Map<String, byte[]> partes = new HashMap<>();
        long total = 0;
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String nome = e.getName();
                boolean interessa = nome.equals("xl/workbook.xml") || nome.equals("xl/_rels/workbook.xml.rels")
                        || nome.equals("xl/sharedStrings.xml") || nome.startsWith("xl/worksheets/sheet");
                if (!interessa || e.isDirectory()) continue;
                byte[] b = lerLimitado(zin, MAX_DESCOMPACTADO - total);
                total += b.length;
                partes.put(nome, b);
            }
        } catch (PlanilhaInvalida e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new PlanilhaInvalida("Não consegui abrir a planilha. Confira se é um arquivo .xlsx.");
        }
        String folha = primeiraAba(partes);
        byte[] sheet = folha == null ? null : partes.get(folha);
        if (sheet == null) throw new PlanilhaInvalida("A planilha não tem nenhuma aba com dados.");
        List<String> textos = partes.containsKey("xl/sharedStrings.xml") ? textosCompartilhados(partes.get("xl/sharedStrings.xml")) : List.of();
        return celulas(sheet, textos);
    }

    private static byte[] lerLimitado(InputStream in, long limite) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        long lido = 0;
        while ((r = in.read(buf)) > 0) {
            lido += r;
            if (lido > limite) throw new PlanilhaInvalida("A planilha é grande demais para importar. Envie só a aba com as tarefas.");
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    /** O caminho da primeira aba do livro, pela ordem do workbook.xml (não pelo nome do arquivo). */
    static String primeiraAba(Map<String, byte[]> partes) {
        String rid = null;
        if (partes.containsKey("xl/workbook.xml")) {
            try {
                XMLStreamReader x = xml(partes.get("xl/workbook.xml"));
                while (x.hasNext() && rid == null) {
                    if (x.next() == XMLStreamConstants.START_ELEMENT && "sheet".equals(x.getLocalName())) {
                        for (int i = 0; i < x.getAttributeCount(); i++) {
                            if ("id".equals(x.getAttributeLocalName(i))) rid = x.getAttributeValue(i);
                        }
                    }
                }
            } catch (Exception ignored) { /* cai no padrão abaixo */ }
        }
        if (rid != null && partes.containsKey("xl/_rels/workbook.xml.rels")) {
            try {
                XMLStreamReader x = xml(partes.get("xl/_rels/workbook.xml.rels"));
                while (x.hasNext()) {
                    if (x.next() == XMLStreamConstants.START_ELEMENT && "Relationship".equals(x.getLocalName())
                            && rid.equals(x.getAttributeValue(null, "Id"))) {
                        String alvo = x.getAttributeValue(null, "Target");
                        if (alvo == null) break;
                        String p = alvo.startsWith("/") ? alvo.substring(1) : "xl/" + alvo;
                        if (partes.containsKey(p)) return p;
                        break;
                    }
                }
            } catch (Exception ignored) { /* cai no padrão abaixo */ }
        }
        if (partes.containsKey("xl/worksheets/sheet1.xml")) return "xl/worksheets/sheet1.xml";
        return partes.keySet().stream().filter(k -> k.startsWith("xl/worksheets/sheet") && k.endsWith(".xml")).sorted().findFirst().orElse(null);
    }

    static List<String> textosCompartilhados(byte[] b) {
        List<String> out = new ArrayList<>();
        try {
            XMLStreamReader x = xml(b);
            StringBuilder atual = null;
            boolean emT = false;
            int fonetica = 0;
            while (x.hasNext()) {
                int ev = x.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String n = x.getLocalName();
                    if ("si".equals(n)) atual = new StringBuilder();
                    else if ("rPh".equals(n)) fonetica++;
                    else if ("t".equals(n) && fonetica == 0) emT = true;
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    String n = x.getLocalName();
                    if ("si".equals(n)) { out.add(atual == null ? "" : atual.toString()); atual = null; }
                    else if ("rPh".equals(n)) fonetica--;
                    else if ("t".equals(n)) emT = false;
                } else if ((ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA) && emT && atual != null) {
                    atual.append(x.getText());
                }
            }
        } catch (Exception e) {
            throw new PlanilhaInvalida("Não consegui ler os textos da planilha.");
        }
        return out;
    }

    static List<List<String>> celulas(byte[] sheet, List<String> textos) {
        List<List<String>> out = new ArrayList<>();
        try {
            XMLStreamReader x = xml(sheet);
            List<String> linha = null;
            int linhaNum = 0;
            String ref = null, tipo = null;
            StringBuilder valor = null;
            boolean capturando = false;
            while (x.hasNext()) {
                int ev = x.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String n = x.getLocalName();
                    if ("row".equals(n)) {
                        int r = parseInt(x.getAttributeValue(null, "r"), linhaNum + 1);
                        while (out.size() < r - 1 && out.size() < MAX_LINHAS) out.add(new ArrayList<>());
                        linhaNum = r;
                        linha = new ArrayList<>();
                        if (out.size() >= MAX_LINHAS) throw muitasLinhas();
                    } else if ("c".equals(n)) {
                        ref = x.getAttributeValue(null, "r");
                        tipo = x.getAttributeValue(null, "t");
                        valor = new StringBuilder();
                    } else if (("v".equals(n) || "t".equals(n)) && valor != null) {
                        capturando = true;
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    String n = x.getLocalName();
                    if ("v".equals(n) || "t".equals(n)) capturando = false;
                    else if ("c".equals(n) && linha != null && valor != null) {
                        int col = coluna(ref, linha.size());
                        if (col < MAX_COLUNAS) {
                            while (linha.size() < col) linha.add("");
                            String v = valor.toString();
                            if ("s".equals(tipo)) {
                                int i = parseInt(v.trim(), -1);
                                v = i >= 0 && i < textos.size() ? textos.get(i) : "";
                            } else if (!"str".equals(tipo) && !"inlineStr".equals(tipo) && !"b".equals(tipo) && !"e".equals(tipo)) {
                                v = numero(v);
                            }
                            if (linha.size() == col) linha.add(v.trim()); else linha.set(col, v.trim());
                        }
                        valor = null;
                    } else if ("row".equals(n) && linha != null) {
                        out.add(linha);
                        linha = null;
                    }
                } else if ((ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA) && capturando && valor != null) {
                    valor.append(x.getText());
                }
            }
        } catch (PlanilhaInvalida e) {
            throw e;
        } catch (Exception e) {
            throw new PlanilhaInvalida("Não consegui ler as células da planilha.");
        }
        return out;
    }

    /** "2025.0" vira "2025"; "46155.0" vira "46155"; o resto fica como veio. */
    static String numero(String v) {
        String s = v == null ? "" : v.trim();
        if (s.isEmpty()) return s;
        try {
            BigDecimal d = new BigDecimal(s);
            return d.stripTrailingZeros().scale() <= 0 ? d.toBigInteger().toString() : d.stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return s;
        }
    }

    /** Índice da coluna (A=0) pela referência "C12"; sem referência, a próxima. */
    static int coluna(String ref, int proxima) {
        if (ref == null || ref.isEmpty()) return proxima;
        int c = 0, i = 0;
        while (i < ref.length() && Character.isLetter(ref.charAt(i))) {
            c = c * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1);
            i++;
            if (c > 16384) return proxima;
        }
        return c == 0 ? proxima : c - 1;
    }

    private static int parseInt(String s, int padrao) {
        try { return s == null ? padrao : Integer.parseInt(s); } catch (NumberFormatException e) { return padrao; }
    }

    private static XMLStreamReader xml(byte[] b) throws Exception {
        XMLInputFactory f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f.createXMLStreamReader(new ByteArrayInputStream(b));
    }

    private static PlanilhaInvalida muitasLinhas() {
        return new PlanilhaInvalida("A planilha tem mais de " + MAX_LINHAS + " linhas. Divida em arquivos menores.");
    }
}
