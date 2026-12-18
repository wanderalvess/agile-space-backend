package com.agilespace.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PlanilhaLeitor - lê .xlsx e .csv sem biblioteca")
class PlanilhaLeitorTest {

    static byte[] xlsx(String sheet, String shared) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            put(z, "xl/workbook.xml", "<workbook xmlns=\"x\" xmlns:r=\"r\"><sheets><sheet name=\"Plan1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            put(z, "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
            if (shared != null) put(z, "xl/sharedStrings.xml", shared);
            put(z, "xl/worksheets/sheet1.xml", sheet);
        }
        return out.toByteArray();
    }

    static void put(ZipOutputStream z, String nome, String conteudo) throws Exception {
        z.putNextEntry(new ZipEntry(nome));
        z.write(conteudo.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }

    @Test
    @DisplayName("textos compartilhados, texto na célula, números e colunas puladas")
    void leXlsx() throws Exception {
        String shared = "<sst><si><t>TAREFA</t></si><si><t>Observação</t></si><si><r><t>DDPDV-</t></r><r><t>1 &amp; 2</t></r></si></sst>";
        String sheet = "<worksheet><sheetData>"
                + "<row r=\"1\"><c r=\"A1\"><v>2025.0</v></c><c r=\"C1\" t=\"s\"><v>0</v></c><c r=\"D1\" t=\"s\"><v>1</v></c></row>"
                + "<row r=\"3\"><c r=\"C3\" t=\"s\"><v>2</v></c><c r=\"D3\" t=\"inlineStr\"><is><t>alinhado</t></is></c></row>"
                + "</sheetData></worksheet>";
        List<List<String>> t = PlanilhaLeitor.ler("x.xlsx", xlsx(sheet, shared));
        assertEquals(3, t.size(), "a linha 2 vazia continua no lugar");
        assertEquals(List.of("2025", "", "TAREFA", "Observação"), t.get(0));
        assertTrue(t.get(1).isEmpty());
        assertEquals("DDPDV-1 & 2", t.get(2).get(2));
        assertEquals("alinhado", t.get(2).get(3));
    }

    @Test
    @DisplayName("recusa XML com entidade externa (não lê arquivos do servidor)")
    void semXxe() throws Exception {
        String sheet = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>&e;</t></is></c></row></sheetData></worksheet>";
        assertThrows(PlanilhaLeitor.PlanilhaInvalida.class, () -> PlanilhaLeitor.ler("x.xlsx", xlsx(sheet, null)));
    }

    @Test
    @DisplayName("csv com ponto e vírgula, aspas e BOM")
    void leCsv() {
        List<List<String>> t = PlanilhaLeitor.ler("x.csv", "\uFEFFTAREFA;Observação\r\nDDPDV-1;\"a; b\"\nDDPDV-2;\"diz \"\"oi\"\"\"\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("TAREFA", "Observação"), t.get(0));
        assertEquals(List.of("DDPDV-1", "a; b"), t.get(1));
        assertEquals("diz \"oi\"", t.get(2).get(1));
    }

    @Test
    @DisplayName(".xls antigo e arquivo vazio dão mensagem clara")
    void formatosRecusados() {
        var e = assertThrows(PlanilhaLeitor.PlanilhaInvalida.class, () -> PlanilhaLeitor.ler("velha.xls", new byte[] {(byte) 0xD0, (byte) 0xCF, 1, 2, 3}));
        assertTrue(e.getMessage().contains(".xlsx"));
        assertThrows(PlanilhaLeitor.PlanilhaInvalida.class, () -> PlanilhaLeitor.ler("x.csv", new byte[0]));
    }

    @Test
    @DisplayName("números: 2025.0 vira 2025, 1.50 vira 1.5; referência de coluna AA = 26")
    void apoio() {
        assertEquals("2025", PlanilhaLeitor.numero("2025.0"));
        assertEquals("1.5", PlanilhaLeitor.numero("1.50"));
        assertEquals("abc", PlanilhaLeitor.numero("abc"));
        assertEquals(26, PlanilhaLeitor.coluna("AA7", 0));
        assertEquals(2, PlanilhaLeitor.coluna("C1", 0));
    }
}
