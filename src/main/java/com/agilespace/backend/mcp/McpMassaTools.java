package com.agilespace.backend.mcp;

import com.agilespace.backend.domain.ApiKeyScope;
import com.agilespace.backend.massa.MassaGerador;
import com.agilespace.backend.massa.MassaReceitaService;
import com.agilespace.backend.massa.MassaService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Massa de dados para tabelas Oracle pelo MCP: um agente gera o script de INSERT (e o de limpeza) a partir de uma
 * receita da squad ou de um DDL. Só gera texto; nunca conecta em banco. Escopo SQUAD_READ, como as receitas são da squad.
 */
@Component
@RequiredArgsConstructor
public class McpMassaTools {

    private final MassaService massaService;
    private final MassaReceitaService receitaService;

    @Tool(description = "Lista as receitas de massa de dados da squad (DDL de tabelas Oracle + como preencher cada coluna), "
            + "salvas em DevTools > Massa de Dados > Tabelas. Use o id em massaGerarDaReceita.")
    public List<MassaReceitaService.Resumo> massaListarReceitas(
            @ToolParam(description = "Id da squad") String squadId,
            ToolContext toolContext) {
        ApiKeyContext ctx = ApiKeyContext.from(toolContext);
        ctx.requireScope(ApiKeyScope.SQUAD_READ);
        ctx.requireSquad(squadId);
        return receitaService.listarDaSquad(squadId);
    }

    @Tool(description = "Gera o script SQL (Oracle) de INSERT de uma receita da squad, em ordem de chave estrangeira (pai antes "
            + "do filho), com CPF/CNPJ válidos e valores que cabem nas colunas, mais o script de limpeza (DELETE) e os avisos "
            + "do que revisar. Não executa nada no banco: devolva o script para a pessoa conferir e rodar em banco de teste.")
    public MassaGerador.Resultado massaGerarDaReceita(
            @ToolParam(description = "Id da squad") String squadId,
            @ToolParam(description = "Id da receita (de massaListarReceitas)") String receitaId,
            @ToolParam(description = "Quantidade de linhas para TODAS as tabelas (1 a 1000); vazio = a da receita", required = false) Integer quantidade,
            @ToolParam(description = "Semente para repetir um lote anterior; vazio = nova", required = false) Long semente,
            ToolContext toolContext) {
        ApiKeyContext ctx = ApiKeyContext.from(toolContext);
        ctx.requireScope(ApiKeyScope.SQUAD_READ);
        ctx.requireSquad(squadId);
        return receitaService.gerar(squadId, receitaId, quantidade, semente);
    }

    @Tool(description = "Gera o script SQL (Oracle) de INSERT a partir de um DDL colado (CREATE TABLE, ALTER TABLE ... "
            + "FOREIGN KEY, ou o resultado da consulta ao ALL_TAB_COLUMNS). Liga filhos aos pais gerados (pelas FKs ou pelo "
            + "nome da chave primária), respeita CHECK, tamanhos e NOT NULL, e devolve também o script de limpeza e os avisos. "
            + "Não executa nada no banco.")
    public MassaGerador.Resultado massaGerarDoDdl(
            @ToolParam(description = "DDL das tabelas (texto)") String ddl,
            @ToolParam(description = "Tabelas e quantidades, ex.: \"PCCLIENT=10, PCPEDC=5, PCPEDI=20\"; vazio = todas com 10", required = false) String tabelas,
            @ToolParam(description = "Colunas: OBRIGATORIAS, RECONHECIDAS (padrão) ou TODAS", required = false) String colunas,
            @ToolParam(description = "Dono das tabelas para prefixar, ex.: WINTHOR; vazio = sem prefixo", required = false) String esquema,
            ToolContext toolContext) {
        ApiKeyContext ctx = ApiKeyContext.from(toolContext);
        ctx.requireScope(ApiKeyScope.SQUAD_READ);
        return massaService.gerar(new MassaService.Pedido(ddl, tabelas(tabelas),
                new MassaGerador.Opcoes(colunas == null || colunas.isBlank() ? null : colunas.trim().toUpperCase(Locale.ROOT),
                        esquema, null, null)));
    }

    @Tool(description = "Lê um DDL Oracle e mostra, para cada tabela e coluna, o tipo, se é obrigatória, chave e ligação, e "
            + "como a massa de dados preencheria (CPF, nome, sequência, vem de outra tabela...). Use antes de gerar para revisar.")
    public MassaGerador.Analise massaAnalisarDdl(
            @ToolParam(description = "DDL das tabelas (texto)") String ddl,
            ToolContext toolContext) {
        ApiKeyContext ctx = ApiKeyContext.from(toolContext);
        ctx.requireScope(ApiKeyScope.SQUAD_READ);
        return massaService.analisar(ddl, null);
    }

    /** "PCCLIENT=10, PCPEDC=5" -> pedidos; tabela sem número fica com 10. */
    static List<MassaGerador.PedidoTabela> tabelas(String texto) {
        List<MassaGerador.PedidoTabela> out = new ArrayList<>();
        if (texto == null || texto.isBlank()) return out;
        for (String parte : texto.split("[,;\\n]")) {
            String p = parte.trim();
            if (p.isEmpty()) continue;
            String[] kv = p.split("[=:]");
            String nome = kv[0].trim().toUpperCase(Locale.ROOT);
            Integer qtd = 10;
            if (kv.length > 1) {
                try {
                    qtd = Integer.valueOf(kv[1].trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Quantidade inválida em \"" + p + "\": use TABELA=numero.");
                }
            }
            out.add(new MassaGerador.PedidoTabela(nome, qtd, null));
        }
        return out;
    }
}
