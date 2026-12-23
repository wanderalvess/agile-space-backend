package com.agilespace.backend.service;

import org.springframework.web.util.HtmlUtils;

import java.util.regex.Pattern;

/**
 * Texto dos artigos escritos no editor visual, que são guardados em HTML. Os títulos viram Markdown para o
 * {@link KnowledgeChunker} separar por seção; sem isto as marcas (classes, estilos) entravam nos trechos, na busca
 * por texto e no que o assistente lê. Conteúdo que não começa como HTML volta igual.
 */
final class KnowledgeHtml {

    private static final Pattern IS_HTML = Pattern.compile("^\\s*<(?:!--|[a-zA-Z])[\\s\\S]*</(?:p|h[1-6]|ul|ol|div|pre|table|blockquote|section|article)\\s*>",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HIDDEN = Pattern.compile("<!--[\\s\\S]*?-->|<(script|style)\\b[\\s\\S]*?</\\1\\s*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK_END = Pattern.compile("</(?:p|div|ul|ol|pre|table|blockquote|section|article)\\s*>", Pattern.CASE_INSENSITIVE);

    private KnowledgeHtml() {
    }

    static String toText(String content) {
        if (content == null || !IS_HTML.matcher(content).find()) {
            return content;
        }
        String s = HIDDEN.matcher(content).replaceAll(" ");
        for (int level = 1; level <= 6; level++) {
            s = s.replaceAll("(?i)<h" + level + "\\b[^>]*>\\s*", "\n\n" + "#".repeat(level) + " ");
        }
        s = s.replaceAll("(?i)</h[1-6]\\s*>", "\n\n")
                .replaceAll("(?i)<li\\b[^>]*>\\s*(?:<p\\b[^>]*>)?", "\n- ")
                .replaceAll("(?i)<br\\s*/?>|</tr\\s*>", "\n")
                .replaceAll("(?i)</t[dh]\\s*>", " | ");
        s = BLOCK_END.matcher(s).replaceAll("\n\n");
        s = HtmlUtils.htmlUnescape(s.replaceAll("<[^>]+>", ""));
        return s.replace('\u00a0', ' ').replaceAll("\\n[ \\t]*\\n\\s*\\n", "\n\n").strip();
    }
}
