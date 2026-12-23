package com.agilespace.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@DisplayName("KnowledgeHtml - texto dos artigos do editor visual para os trechos da busca")
class KnowledgeHtmlTest {

    @Test
    @DisplayName("Título vira seção e as marcas não entram no trecho")
    void htmlBecomesSections() {
        List<KnowledgeChunker.Chunk> chunks = KnowledgeChunker.chunk(KnowledgeHtml.toText(
                "<p class=\"x\">Intro &amp; in&iacute;cio</p><h2 style=\"a\">Deploy</h2><ul><li><p>um</p></li><li>dois</li></ul><script>x()</script>"));
        assertEquals(2, chunks.size());
        assertEquals("Intro & início", chunks.get(0).text());
        assertEquals("Deploy", chunks.get(1).headingPath());
        assertFalse(chunks.get(1).text().contains("<"));
        assertEquals(List.of("- um", "- dois"), chunks.get(1).text().lines().filter(l -> !l.isBlank()).toList());
    }

    @Test
    @DisplayName("Markdown e texto comum ficam iguais")
    void otherTextUntouched() {
        for (String s : new String[]{"# T\n\nlista <b>x</b>", "a < b e c > d", "<T> genérico em Java", ""}) {
            assertEquals(s, KnowledgeHtml.toText(s));
        }
    }
}
