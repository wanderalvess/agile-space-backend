package com.agilespace.backend.massa;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

/**
 * Massa de dados para tabelas Oracle a partir do DDL colado: análise (como cada coluna seria preenchida) e geração dos
 * scripts. Mesmo motor para a tela, a API v1 e o MCP. Só produz texto; nunca abre conexão com banco.
 */
@Service
public class MassaService {

    static final int MAX_DDL = 1_000_000;
    static final int MAX_TABELAS = 30;
    static final int MAX_LINHAS = 1_000;
    static final int MAX_TOTAL = 20_000;
    static final long MAX_CELULAS = 1_500_000;
    static final ZoneId ZONA = ZoneId.of("America/Sao_Paulo");

    public record Pedido(String ddl, List<MassaGerador.PedidoTabela> tabelas, MassaGerador.Opcoes opcoes) {}

    private final Clock clock;

    public MassaService() {
        this(Clock.system(ZONA));
    }

    MassaService(Clock clock) {
        this.clock = clock;
    }

    public MassaGerador.Analise analisar(String ddl, MassaGerador.Opcoes opcoes) {
        checarDdl(ddl);
        DdlParser.Resultado lido = DdlParser.ler(ddl);
        if (lido.tabelas().size() > MAX_TABELAS) {
            throw new IllegalArgumentException("São " + lido.tabelas().size() + " tabelas: o máximo é " + MAX_TABELAS + " por vez.");
        }
        return MassaGerador.analisar(lido, opcoes);
    }

    public MassaGerador.Resultado gerar(Pedido pedido) {
        if (pedido == null) throw new IllegalArgumentException("Envie o DDL e as tabelas a gerar.");
        checarDdl(pedido.ddl());
        List<MassaGerador.PedidoTabela> tabelas = pedido.tabelas() == null ? List.of() : pedido.tabelas();
        DdlParser.Resultado lido = DdlParser.ler(pedido.ddl());
        if (tabelas.isEmpty()) {
            // Sem escolha: todas as tabelas do DDL com 10 linhas.
            tabelas = lido.tabelas().stream().map(t -> new MassaGerador.PedidoTabela(t.nome(), 10, null)).toList();
        }
        if (tabelas.isEmpty()) throw new IllegalArgumentException("Nenhuma tabela encontrada no DDL.");
        if (tabelas.size() > MAX_TABELAS) throw new IllegalArgumentException("O máximo é " + MAX_TABELAS + " tabelas por vez.");
        long total = 0, celulas = 0;
        for (MassaGerador.PedidoTabela t : tabelas) {
            int q = t.quantidade() == null ? 10 : t.quantidade();
            if (q < 0 || q > MAX_LINHAS) {
                throw new IllegalArgumentException("Quantidade de " + t.nome() + " fora do limite: de 0 a " + MAX_LINHAS + " linhas por tabela.");
            }
            total += q;
            int cols = lido.tabelas().stream().filter(x -> x.nome().equalsIgnoreCase(t.nome())).findFirst()
                    .map(x -> x.colunas().size()).orElse(0);
            celulas += (long) q * cols;
        }
        if (total > MAX_TOTAL) throw new IllegalArgumentException("São " + total + " linhas: o máximo é " + MAX_TOTAL + " por vez.");
        if (celulas > MAX_CELULAS) {
            throw new IllegalArgumentException("Lote grande demais (" + celulas + " valores). Diminua as quantidades ou gere em partes.");
        }
        MassaGerador.Opcoes o = pedido.opcoes();
        if (o != null && o.esquema() != null && !o.esquema().isBlank() && !o.esquema().trim().matches("[A-Za-z][\\w$#]{0,127}")) {
            throw new IllegalArgumentException("Esquema inválido: use só o nome do dono das tabelas (ex.: WINTHOR).");
        }
        if (o != null && o.colunas() != null
                && !List.of("OBRIGATORIAS", "RECONHECIDAS", "TODAS").contains(o.colunas().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Colunas: use OBRIGATORIAS, RECONHECIDAS ou TODAS.");
        }
        return MassaGerador.gerar(lido, tabelas, o, LocalDateTime.now(clock));
    }

    private static void checarDdl(String ddl) {
        if (ddl == null || ddl.isBlank()) throw new IllegalArgumentException("Cole o DDL das tabelas.");
        if (ddl.length() > MAX_DDL) throw new IllegalArgumentException("O DDL passou de 1 MB. Cole só as tabelas que vai usar.");
    }
}
