package com.agilespace.backend.massa;

import com.agilespace.backend.massa.MassaModelo.Aviso;
import com.agilespace.backend.massa.MassaModelo.ChaveEstrangeira;
import com.agilespace.backend.massa.MassaModelo.Coluna;
import com.agilespace.backend.massa.MassaModelo.Tabela;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Gera massa de teste para tabelas Oracle a partir da estrutura lida do DDL: escolhe como preencher cada coluna (pelo
 * nome, tipo, CHECK e chaves), põe as tabelas na ordem das chaves estrangeiras (pai antes do filho), liga os filhos aos
 * pais gerados no mesmo lote e escreve o script de INSERT e o de limpeza. Só produz texto: nada é executado em banco.
 */
public final class MassaGerador {

    private MassaGerador() {}

    // ------------------------------------------------------------------ contrato

    /** Como preencher uma coluna. Ver {@link Tipo} para os valores de {@code tipo}. */
    public record Regra(String tipo, String valor, List<String> valores, Long inicio, Long passo, String ref) {
        public static Regra de(Tipo t) {
            return new Regra(t.name(), null, null, null, null, null);
        }
    }

    public record PedidoTabela(String nome, Integer quantidade, Map<String, Regra> regras) {}

    /**
     * @param colunas    OBRIGATORIAS (só NOT NULL, PK e FK), RECONHECIDAS (+ opcionais com significado conhecido) ou TODAS
     * @param esquema    prefixo do dono das tabelas (ex.: WINTHOR); vazio = sem prefixo
     * @param maiusculas texto em MAIÚSCULAS e sem acento (padrão de muitos sistemas legados)
     * @param semente    mesma semente + mesmas opções = mesmos valores; null = sorteada
     */
    public record Opcoes(String colunas, String esquema, Boolean maiusculas, Long semente) {
        static final Opcoes PADRAO = new Opcoes("RECONHECIDAS", null, true, null);
    }

    public record Resumo(String tabela, int linhas, int colunas) {}

    public record Amostra(String tabela, List<String> colunas, List<List<String>> linhas) {}

    public record Resultado(String sql, String limpeza, List<Resumo> ordem, List<Amostra> amostras, List<Aviso> avisos, long semente) {}

    public record ColunaAnalise(String nome, String tipo, boolean obrigatoria, boolean chavePrimaria, String referencia,
                                boolean referenciaInferida, String padrao, String comentario, List<String> permitidos, String sugestao, String sugestaoTexto,
                                boolean incluida) {}

    public record TabelaAnalise(String nome, List<String> chavePrimaria, List<ColunaAnalise> colunas, int obrigatorias) {}

    public record Analise(List<TabelaAnalise> tabelas, List<Aviso> avisos, List<String> tipos) {}

    /** Formas de preencher. As que só fazem sentido como escolha explícita ficam no fim. */
    public enum Tipo {
        SEQUENCIA("Sequência"), REFERENCIA("Vem de outra tabela"), PADRAO("Valor padrão do banco"), PERMITIDOS("Um dos valores do CHECK"),
        CPF("CPF válido"), CNPJ("CNPJ válido"), NOME_PESSOA("Nome de pessoa"), RAZAO_SOCIAL("Razão social"), FANTASIA("Nome fantasia"),
        PRODUTO("Descrição de produto"), EMAIL("E-mail"), TELEFONE("Telefone"), CEP("CEP"), ENDERECO("Endereço"),
        NUMERO_ENDERECO("Número do endereço"), COMPLEMENTO("Complemento"), BAIRRO("Bairro"), CIDADE("Cidade"), UF("UF"),
        PAIS("País"), IE("Inscrição estadual (ISENTO)"), DATA("Data recente"), DATA_CADASTRO("Data de cadastro"),
        DATA_NASCIMENTO("Data de nascimento"), VALOR("Valor em dinheiro"), QUANTIDADE("Quantidade"), PERCENTUAL("Percentual"),
        EMBALAGEM("Embalagem (UN, CX 12...)"), FLAG("S ou N (fica N)"), CODIGO_SEM_ORIGEM("Código de outra tabela (fica 1, revise)"), OBSERVACAO("Observação"),
        TEXTO("Texto de teste"), NUMERO("Número"), NULO("Nulo"), OMITIR("Fora do INSERT"), FIXO("Valor fixo"), LISTA("Lista de valores");

        public final String rotulo;

        Tipo(String rotulo) { this.rotulo = rotulo; }

        static Tipo de(String s) {
            if (s == null || s.isBlank()) return null;
            try {
                return Tipo.valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** Opcionais que entram no modo RECONHECIDAS: dados cadastrais que deixam o registro "com cara de real". */
    static final Set<Tipo> RECONHECIDOS = EnumSet.of(Tipo.CPF, Tipo.CNPJ, Tipo.NOME_PESSOA, Tipo.RAZAO_SOCIAL, Tipo.FANTASIA,
            Tipo.PRODUTO, Tipo.EMAIL, Tipo.TELEFONE, Tipo.CEP, Tipo.ENDERECO, Tipo.NUMERO_ENDERECO, Tipo.BAIRRO, Tipo.CIDADE,
            Tipo.UF, Tipo.PAIS, Tipo.IE, Tipo.DATA_CADASTRO, Tipo.DATA_NASCIMENTO, Tipo.REFERENCIA);

    // ------------------------------------------------------------------ análise

    public static Analise analisar(DdlParser.Resultado lido, Opcoes opcoes) {
        Opcoes o = opcoes == null ? Opcoes.PADRAO : opcoes;
        Map<String, String> pkUnicas = pkUnicas(lido.tabelas());
        List<TabelaAnalise> out = new ArrayList<>();
        for (Tabela t : lido.tabelas()) {
            List<ColunaAnalise> cols = new ArrayList<>();
            int obrig = 0;
            for (Coluna c : t.colunas()) {
                if (c.obrigatoria()) obrig++;
                Tipo s = sugerir(t, c, pkUnicas);
                ChaveEstrangeira fk = t.fkDa(c.nome());
                String inferida = fk == null ? inferir(t, c, pkUnicas) : null;
                String ref = fk != null ? fk.tabelaRef() + "." + refColuna(fk, c.nome()) : inferida;
                cols.add(new ColunaAnalise(c.nome(), tipoTexto(c), c.obrigatoria(), t.chavePrimaria().contains(c.nome()), ref,
                        inferida != null, c.padrao(), c.comentario(), c.permitidos(), s.name(), s.rotulo, incluir(t, c, s, o)));
            }
            out.add(new TabelaAnalise(t.nome(), t.chavePrimaria(), List.copyOf(cols), obrig));
        }
        List<String> tipos = Arrays.stream(Tipo.values()).map(Enum::name).toList();
        return new Analise(List.copyOf(out), lido.avisos(), tipos);
    }

    static String tipoTexto(Coluna c) {
        if (c.numero() && c.precisao() != null) return c.tipo() + "(" + c.precisao() + (c.casasDecimais() > 0 ? "," + c.casasDecimais() : "") + ")";
        if (c.tamanho() != null && c.texto()) return c.tipo() + "(" + c.tamanho() + ")";
        return c.tipo();
    }

    private static String refColuna(ChaveEstrangeira fk, String coluna) {
        int i = 0;
        for (String c : fk.colunas()) {
            if (c.equalsIgnoreCase(coluna)) break;
            i++;
        }
        return i < fk.colunasRef().size() ? fk.colunasRef().get(i) : coluna;
    }

    private static final Pattern COD = Pattern.compile("^(COD|NUM|ID|SEQ).*|.*(ID)$");

    /** Melhor forma de preencher a coluna sem a pessoa dizer nada. */
    /**
     * Chaves primárias de uma coluna só, por nome de coluna (CODCLI -> PCCLIENT). Nome que é chave de duas tabelas fica
     * de fora: não dá para saber qual é o pai.
     */
    static Map<String, String> pkUnicas(Collection<Tabela> tabelas) {
        Map<String, String> out = new HashMap<>();
        Set<String> repetidas = new HashSet<>();
        for (Tabela t : tabelas) {
            if (t.chavePrimaria().size() != 1) continue;
            String col = t.chavePrimaria().get(0);
            if (out.containsKey(col)) repetidas.add(col);
            else out.put(col, t.nome());
        }
        repetidas.forEach(out::remove);
        return out;
    }

    /**
     * Ligação não declarada no banco (comum em sistemas legados): a coluna tem o nome da chave primária de outra tabela
     * do lote. Não vale para a própria chave primária simples da tabela.
     */
    static String inferir(Tabela t, Coluna c, Map<String, String> pkUnicas) {
        String dono = pkUnicas.get(c.nome());
        if (dono == null || dono.equals(t.nome())) return null;
        if (t.chavePrimaria().size() == 1 && t.chavePrimaria().get(0).equals(c.nome())) return null;
        return dono + "." + c.nome();
    }

    static Tipo sugerir(Tabela t, Coluna c, Map<String, String> pkUnicas) {
        String n = c.nome().toUpperCase(Locale.ROOT);
        String tab = t.nome().toUpperCase(Locale.ROOT);
        boolean pk = t.chavePrimaria().contains(c.nome());
        ChaveEstrangeira fk = t.fkDa(c.nome());
        if (fk != null || inferir(t, c, pkUnicas) != null) return Tipo.REFERENCIA;
        if (pk) return Tipo.SEQUENCIA;
        if (c.binario()) return Tipo.OMITIR;
        if (c.padrao() != null && !c.padrao().isBlank()) return Tipo.PADRAO;
        if (c.permitidos() != null && !c.permitidos().isEmpty()) return Tipo.PERMITIDOS;

        if (c.data()) {
            if (n.contains("NASC")) return Tipo.DATA_NASCIMENTO;
            if (n.contains("CADASTR") || n.contains("INCLUS") || n.contains("EMISSAO")) return Tipo.DATA_CADASTRO;
            return Tipo.DATA;
        }
        if (c.texto()) {
            int len = c.tamanho() == null ? 4000 : c.tamanho();
            if (n.contains("EMAIL")) return Tipo.EMAIL;
            if (n.contains("CPF")) return Tipo.CPF;
            if (n.contains("CNPJ") || n.startsWith("CGC")) return Tipo.CNPJ;
            if (n.equals("CEP") || n.startsWith("CEP") || n.endsWith("CEP")) return Tipo.CEP;
            if (n.contains("TELEF") || n.startsWith("TEL") || n.contains("FONE") || n.contains("CELULAR") || n.startsWith("FAX")) return Tipo.TELEFONE;
            if (n.contains("BAIRRO")) return Tipo.BAIRRO;
            if (n.contains("MUNIC") || n.contains("CIDADE")) return Tipo.CIDADE;
            if (n.equals("UF") || n.startsWith("ESTADO") || (n.endsWith("UF") && len <= 2) || (n.startsWith("EST") && len == 2)) return Tipo.UF;
            if (n.contains("PAIS")) return Tipo.PAIS;
            if (n.contains("COMPLEMENTO")) return Tipo.COMPLEMENTO;
            if (n.contains("NUMERO") && !n.startsWith("NUMEROPED")) return Tipo.NUMERO_ENDERECO;
            if (n.contains("ENDER") || n.contains("LOGRAD") || n.startsWith("RUA")) return Tipo.ENDERECO;
            if (n.startsWith("IE") && len >= 6) return Tipo.IE;
            if (n.contains("FANTASIA")) return Tipo.FANTASIA;
            if (n.contains("RAZAO")) return Tipo.RAZAO_SOCIAL;
            if (n.equals("FORNECEDOR") || (n.startsWith("NOME") && tab.contains("FORNEC"))) return Tipo.RAZAO_SOCIAL;
            if (n.equals("CLIENTE") || n.startsWith("NOME") || n.equals("CONTATO")) return Tipo.NOME_PESSOA;
            if ((n.startsWith("DESCRI") || n.equals("DESCRICAO")) && tab.contains("PROD")) return Tipo.PRODUTO;
            if (n.startsWith("OBS")) return Tipo.OBSERVACAO;
            if (n.startsWith("EMBALAGEM") || n.equals("UNIDADE") || n.startsWith("UNIDADE")) return Tipo.EMBALAGEM;
            if (c.obrigatoria() && len >= 2 && COD.matcher(n).matches()) return Tipo.CODIGO_SEM_ORIGEM;
            if (len <= 1) return Tipo.FLAG;
            return Tipo.TEXTO;
        }
        if (c.numero()) {
            if (n.startsWith("VL") || n.contains("PRECO") || n.startsWith("PVENDA") || n.startsWith("PCUSTO") || n.contains("VALOR")
                    || n.startsWith("PTABELA") || n.contains("CUSTO") || n.contains("PESO") || n.startsWith("LIMCRED")
                    || n.contains("CREDITO") || n.contains("SALDO")) return Tipo.VALOR;
            if (n.startsWith("QT") || n.startsWith("QUANT")) return Tipo.QUANTIDADE;
            if (n.startsWith("PERC") || n.startsWith("PERCENT")) return Tipo.PERCENTUAL;
            if (c.obrigatoria() && COD.matcher(n).matches()) return Tipo.CODIGO_SEM_ORIGEM;
            return Tipo.NUMERO;
        }
        return Tipo.OMITIR;
    }

    /** A coluna entra no INSERT neste modo, sem regra explícita? */
    static boolean incluir(Tabela t, Coluna c, Tipo s, Opcoes o) {
        if (s == Tipo.OMITIR || s == Tipo.PADRAO) return false;
        if (c.obrigatoria() || t.chavePrimaria().contains(c.nome())) return true;
        String modo = o.colunas() == null ? "RECONHECIDAS" : o.colunas().toUpperCase(Locale.ROOT);
        return switch (modo) {
            case "TODAS" -> s != Tipo.REFERENCIA;
            case "OBRIGATORIAS" -> false;
            default -> RECONHECIDOS.contains(s) && s != Tipo.REFERENCIA;
        };
    }

    // ------------------------------------------------------------------ geração

    /** Valor de uma célula: o literal SQL, o texto para a prévia e se dá para usar numa limpeza (não é expressão). */
    record Valor(String sql, String exibicao, boolean literal) {
        static final Valor NULL = new Valor("NULL", "", true);
    }

    private static final class Plano {
        final Tabela tabela;
        final int quantidade;
        final Map<String, Regra> regras;
        final List<Coluna> colunas = new ArrayList<>();
        final Map<String, Tipo> tipo = new HashMap<>();
        final List<Map<String, Valor>> linhas = new ArrayList<>();
        List<String> pais = List.of();

        Plano(Tabela tabela, int quantidade, Map<String, Regra> regras) {
            this.tabela = tabela;
            this.quantidade = quantidade;
            this.regras = regras;
        }
    }

    public static Resultado gerar(DdlParser.Resultado lido, List<PedidoTabela> pedidos, Opcoes opcoes, LocalDateTime agora) {
        Opcoes o = opcoes == null ? Opcoes.PADRAO : opcoes;
        long semente = o.semente() != null ? o.semente() : new Random().nextLong() & 0xFFFFFFFFL;
        Random r = new Random(semente);
        boolean maiusculas = o.maiusculas() == null || o.maiusculas();
        List<Aviso> avisos = new ArrayList<>(lido.avisos());

        Map<String, Tabela> porNome = new LinkedHashMap<>();
        for (Tabela t : lido.tabelas()) porNome.put(t.nome(), t);
        Map<String, Plano> planos = new LinkedHashMap<>();
        for (PedidoTabela p : pedidos) {
            String nome = p.nome() == null ? "" : p.nome().trim();
            Tabela t = porNome.get(nome);
            if (t == null) t = porNome.get(nome.toUpperCase(Locale.ROOT));
            if (t == null) {
                avisos.add(new Aviso(nome, null, "A tabela " + nome + " não está no DDL colado: ficou de fora."));
                continue;
            }
            int qtd = p.quantidade() == null ? 10 : p.quantidade();
            if (qtd <= 0) continue;
            Map<String, Regra> regras = new HashMap<>();
            if (p.regras() != null) p.regras().forEach((k, v) -> { if (k != null && v != null) regras.put(k.toUpperCase(Locale.ROOT), v); });
            planos.put(t.nome(), new Plano(t, qtd, regras));
        }

        Map<String, String> pkUnicas = pkUnicas(planos.values().stream().map(pl -> pl.tabela).toList());
        // Escolhe as colunas e a forma de cada uma.
        for (Plano p : planos.values()) {
            for (Coluna c : p.tabela.colunas()) {
                Regra regra = p.regras.get(c.nome().toUpperCase(Locale.ROOT));
                Tipo explicito = regra == null ? null : Tipo.de(regra.tipo());
                Tipo t = explicito != null ? explicito : sugerir(p.tabela, c, pkUnicas);
                boolean entra = explicito != null ? (t != Tipo.OMITIR && t != Tipo.PADRAO) : incluir(p.tabela, c, t, o);
                if (t == Tipo.REFERENCIA && explicito == null) {
                    String alvo = alvoReferencia(p.tabela, c, regra, pkUnicas);
                    if (alvo == null || !planos.containsKey(alvo.split("\\.")[0])) {
                        if (c.obrigatoria()) {
                            t = Tipo.CODIGO_SEM_ORIGEM;
                            entra = true;
                        } else {
                            entra = false;
                        }
                    } else if (!c.obrigatoria() && "OBRIGATORIAS".equalsIgnoreCase(o.colunas())) {
                        entra = false;
                    } else {
                        entra = true;
                    }
                }
                if (!entra) {
                    if (c.obrigatoria() && t == Tipo.OMITIR && (c.padrao() == null || c.padrao().isBlank())) {
                        avisos.add(new Aviso(p.tabela.nome(), c.nome(), c.nome() + " é obrigatória e ficou fora do INSERT: o banco vai recusar."));
                    }
                    continue;
                }
                p.colunas.add(c);
                p.tipo.put(c.nome(), t);
                if (t == Tipo.NULO && c.obrigatoria()) {
                    avisos.add(new Aviso(p.tabela.nome(), c.nome(), c.nome() + " é obrigatória e está como nulo: o banco vai recusar."));
                }
            }
        }

        List<Plano> ordem = ordenar(planos, avisos, pkUnicas);
        LocalDate hoje = agora.toLocalDate();
        Set<String> avisados = new HashSet<>();
        for (Plano p : ordem) gerarLinhas(p, planos, r, hoje, maiusculas, avisos, avisados, pkUnicas);

        String esquema = o.esquema() == null || o.esquema().isBlank() ? "" : identificador(o.esquema().trim().toUpperCase(Locale.ROOT)) + ".";
        String sql = escreverInserts(ordem, esquema, agora, semente);
        String limpeza = escreverLimpeza(ordem, esquema, avisos);

        List<Resumo> resumo = new ArrayList<>();
        List<Amostra> amostras = new ArrayList<>();
        for (Plano p : ordem) {
            resumo.add(new Resumo(p.tabela.nome(), p.linhas.size(), p.colunas.size()));
            List<String> cols = p.colunas.stream().map(Coluna::nome).toList();
            List<List<String>> linhas = new ArrayList<>();
            for (int i = 0; i < Math.min(5, p.linhas.size()); i++) {
                Map<String, Valor> l = p.linhas.get(i);
                linhas.add(cols.stream().map(c -> l.get(c).exibicao()).toList());
            }
            amostras.add(new Amostra(p.tabela.nome(), cols, linhas));
        }
        return new Resultado(sql, limpeza, List.copyOf(resumo), List.copyOf(amostras), dedup(avisos), semente);
    }

    private static List<Aviso> dedup(List<Aviso> avisos) {
        return List.copyOf(new LinkedHashSet<>(avisos));
    }

    /** "TABELA.COLUNA" de onde a coluna tira o valor: regra explícita ou FK declarada. */
    private static String alvoReferencia(Tabela t, Coluna c, Regra regra, Map<String, String> pkUnicas) {
        if (regra != null && regra.ref() != null && regra.ref().contains(".")) return regra.ref().trim().toUpperCase(Locale.ROOT);
        ChaveEstrangeira fk = t.fkDa(c.nome());
        return fk != null ? fk.tabelaRef() + "." + refColuna(fk, c.nome()) : inferir(t, c, pkUnicas);
    }

    /** Pai antes do filho (FKs e referências explícitas). Ciclo: mantém a ordem colada e avisa. */
    private static List<Plano> ordenar(Map<String, Plano> planos, List<Aviso> avisos, Map<String, String> pkUnicas) {
        Map<String, Set<String>> pais = new LinkedHashMap<>();
        for (Plano p : planos.values()) {
            Set<String> s = new LinkedHashSet<>();
            for (Coluna c : p.colunas) {
                if (p.tipo.get(c.nome()) != Tipo.REFERENCIA) continue;
                String alvo = alvoReferencia(p.tabela, c, p.regras.get(c.nome().toUpperCase(Locale.ROOT)), pkUnicas);
                if (alvo == null) continue;
                String pai = alvo.split("\\.")[0];
                if (!pai.equals(p.tabela.nome()) && planos.containsKey(pai)) s.add(pai);
            }
            pais.put(p.tabela.nome(), s);
        }
        List<Plano> out = new ArrayList<>();
        Set<String> feitos = new HashSet<>();
        boolean avancou = true;
        while (out.size() < planos.size() && avancou) {
            avancou = false;
            for (Plano p : planos.values()) {
                if (feitos.contains(p.tabela.nome())) continue;
                if (feitos.containsAll(pais.get(p.tabela.nome()))) {
                    out.add(p);
                    feitos.add(p.tabela.nome());
                    avancou = true;
                }
            }
        }
        if (out.size() < planos.size()) {
            List<String> resto = new ArrayList<>();
            for (Plano p : planos.values()) {
                if (!feitos.contains(p.tabela.nome())) {
                    out.add(p);
                    resto.add(p.tabela.nome());
                }
            }
            avisos.add(new Aviso(null, null, "As tabelas " + String.join(", ", resto) + " dependem umas das outras (ciclo): "
                    + "a ordem do script pode não bastar. Desligue uma das referências ou ajuste à mão."));
        }
        return out;
    }

    private static void gerarLinhas(Plano p, Map<String, Plano> planos, Random r, LocalDate hoje, boolean maiusculas,
                                     List<Aviso> avisos, Set<String> avisados, Map<String, String> pkUnicas) {
        Map<String, Long> seq = new HashMap<>();
        Map<String, Map<String, Long>> seqPorPai = new HashMap<>();
        List<String> pk = p.tabela.chavePrimaria();
        // Tabelas-pai na ordem das colunas: a primeira distribui os filhos pela posição; as outras giram dentro de cada
        // pai, para o mesmo pedido não receber o mesmo produto duas vezes (o que furaria uma chave pedido+produto).
        List<String> paisDaTabela = new ArrayList<>();
        for (Coluna c : p.colunas) {
            if (p.tipo.get(c.nome()) != Tipo.REFERENCIA) continue;
            String alvo = alvoReferencia(p.tabela, c, p.regras.get(c.nome().toUpperCase(Locale.ROOT)), pkUnicas);
            if (alvo == null) continue;
            String pai = alvo.split("\\.")[0];
            if (!pai.equals(p.tabela.nome()) && planos.containsKey(pai) && !paisDaTabela.contains(pai)) paisDaTabela.add(pai);
        }
        p.pais = paisDaTabela;
        for (int i = 0; i < p.quantidade; i++) {
            MassaValores.Linha ctx = MassaValores.linha(r);
            Map<String, Valor> linha = new LinkedHashMap<>();
            // 1) referências primeiro (a PK composta pode depender delas)
            for (Coluna c : p.colunas) {
                if (p.tipo.get(c.nome()) != Tipo.REFERENCIA) continue;
                linha.put(c.nome(), referencia(p, c, i, planos, linha, avisos, avisados, pkUnicas));
            }
            // 2) o resto
            for (Coluna c : p.colunas) {
                if (linha.containsKey(c.nome())) continue;
                Tipo t = p.tipo.get(c.nome());
                Regra regra = p.regras.get(c.nome().toUpperCase(Locale.ROOT));
                Valor v;
                if (t == Tipo.SEQUENCIA) {
                    boolean composta = pk.size() > 1 && pk.contains(c.nome());
                    if (composta && (regra == null || regra.inicio() == null)) {
                        String grupo = grupoPai(p, linha, c.nome());
                        long n = seqPorPai.computeIfAbsent(c.nome(), k -> new HashMap<>()).merge(grupo, 1L, Long::sum);
                        v = numeroOuTexto(c, n, avisos, p.tabela.nome());
                    } else {
                        long inicio = regra != null && regra.inicio() != null ? regra.inicio() : inicioPadrao(c, p.quantidade);
                        long passo = regra != null && regra.passo() != null && regra.passo() != 0 ? regra.passo() : 1;
                        long n = seq.merge(c.nome(), 0L, (a, b) -> a + 1);
                        v = numeroOuTexto(c, inicio + n * passo, avisos, p.tabela.nome());
                    }
                } else {
                    v = valor(c, t, regra, i, ctx, r, hoje, maiusculas, p.tabela, avisos, avisados);
                }
                linha.put(c.nome(), v);
            }
            p.linhas.add(linha);
        }
    }

    private static String grupoPai(Plano p, Map<String, Valor> linha, String coluna) {
        StringBuilder sb = new StringBuilder();
        for (String c : p.tabela.chavePrimaria()) {
            if (c.equals(coluna)) continue;
            Valor v = linha.get(c);
            if (v != null) sb.append(v.sql()).append('|');
        }
        return sb.toString();
    }

    private static Valor referencia(Plano p, Coluna c, int i, Map<String, Plano> planos, Map<String, Valor> linha,
                                    List<Aviso> avisos, Set<String> avisados, Map<String, String> pkUnicas) {
        String alvo = alvoReferencia(p.tabela, c, p.regras.get(c.nome().toUpperCase(Locale.ROOT)), pkUnicas);
        if (alvo == null || !alvo.contains(".")) return codigoSemOrigem(p, c, avisos, avisados);
        String[] partes = alvo.split("\\.");
        Plano pai = planos.get(partes[0]);
        if (pai == null) {
            if (avisados.add(p.tabela.nome() + "." + c.nome())) {
                avisos.add(new Aviso(p.tabela.nome(), c.nome(), c.nome() + " vem de " + alvo + ", que não está no lote: "
                        + "inclua " + partes[0] + " ou defina um valor fixo que já exista."));
            }
            return codigoSemOrigem(p, c, avisos, avisados);
        }
        if (pai == p) {
            // Auto-referência (ex.: cliente principal): aponta para a própria linha.
            Valor proprio = linha.get(partes[1]);
            return proprio != null ? proprio : Valor.NULL;
        }
        if (pai.linhas.isEmpty()) return Valor.NULL;
        // Mesma posição para todas as colunas da linha: numa FK composta, todas vêm do mesmo pai.
        int idx = indicePai(p, pai, i, planos);
        Valor v = pai.linhas.get(idx).get(partes[1]);
        if (v == null) {
            if (avisados.add(p.tabela.nome() + "." + c.nome() + ":col")) {
                avisos.add(new Aviso(p.tabela.nome(), c.nome(), alvo + " não foi gerada (a coluna ficou fora do INSERT de " + partes[0] + ")."));
            }
            return codigoSemOrigem(p, c, avisos, avisados);
        }
        return v;
    }

    /**
     * Qual linha do pai a linha {@code i} do filho usa. Primeiro pai: i % n (10 pedidos, 30 itens -> 3 itens por pedido).
     * Demais pais: dentro de cada linha do primeiro pai, avança um a cada filho, então os itens de um mesmo pedido
     * pegam produtos diferentes enquanto houver produtos.
     */
    static int indicePai(Plano p, Plano pai, int i, Map<String, Plano> planos) {
        int n = pai.linhas.size();
        if (p.pais.isEmpty() || p.pais.get(0).equals(pai.tabela.nome())) return i % n;
        Plano primeiro = planos.get(p.pais.get(0));
        int n1 = primeiro == null || primeiro.linhas.isEmpty() ? 1 : primeiro.linhas.size();
        return ((i % n1) + (i / n1)) % n;
    }

    private static Valor codigoSemOrigem(Plano p, Coluna c, List<Aviso> avisos, Set<String> avisados) {
        if (avisados.add(p.tabela.nome() + "." + c.nome() + ":cod")) {
            avisos.add(new Aviso(p.tabela.nome(), c.nome(), c.nome() + " é obrigatória e parece código de outra tabela: "
                    + "ficou 1. Confira se esse código existe no banco ou defina um valor fixo."));
        }
        return c.numero() ? new Valor("1", "1", true) : texto(c, "1", false);
    }

    static long inicioPadrao(Coluna c, int quantidade) {
        Integer d = c.numero() ? c.digitosInteiros() : (c.tamanho() == null ? null : c.tamanho());
        if (d == null || d >= 7) return 900001;
        if (d <= 2) return 1;
        long max = (long) Math.pow(10, d) - 1;
        long inicio = 9 * (long) Math.pow(10, d - 1) + 1;
        if (inicio + quantidade - 1 > max) inicio = Math.max(1, max - quantidade + 1);
        return inicio;
    }

    private static Valor numeroOuTexto(Coluna c, long n, List<Aviso> avisos, String tabela) {
        if (c.numero()) {
            Integer d = c.digitosInteiros();
            if (d != null && String.valueOf(Math.abs(n)).length() > d) {
                avisos.add(new Aviso(tabela, c.nome(), "A sequência de " + c.nome() + " passou do tamanho da coluna (" + tipoTexto(c) + "): ajuste o início."));
            }
            return new Valor(String.valueOf(n), String.valueOf(n), true);
        }
        int len = c.tamanho() == null ? 30 : c.tamanho();
        String s = "TST" + n;
        if (s.length() > len) s = String.valueOf(n);
        if (s.length() > len) {
            avisos.add(new Aviso(tabela, c.nome(), "A sequência de " + c.nome() + " não cabe em " + tipoTexto(c) + "."));
            s = s.substring(s.length() - len);
        }
        return new Valor(literal(s), s, true);
    }

    private static Valor valor(Coluna c, Tipo t, Regra regra, int i, MassaValores.Linha ctx, Random r, LocalDate hoje,
                               boolean maiusculas, Tabela tabela, List<Aviso> avisos, Set<String> avisados) {
        int len = c.tamanho() == null ? 4000 : c.tamanho();
        return switch (t) {
            case FIXO -> fixo(c, regra == null ? null : regra.valor(), tabela, avisos, avisados);
            case LISTA -> {
                List<String> vals = regra == null || regra.valores() == null ? List.of() : regra.valores().stream().filter(Objects::nonNull).toList();
                yield vals.isEmpty() ? Valor.NULL : fixo(c, vals.get(i % vals.size()), tabela, avisos, avisados);
            }
            case PERMITIDOS -> c.permitidos() == null || c.permitidos().isEmpty()
                    ? Valor.NULL : fixo(c, c.permitidos().get(r.nextInt(c.permitidos().size())), tabela, avisos, avisados);
            case NULO -> Valor.NULL;
            case CPF -> texto(c, MassaValores.cpf(r, len >= 14), false);
            case CNPJ -> texto(c, MassaValores.cnpj(r, len >= 18), false);
            case NOME_PESSOA -> texto(c, ctx.nomePessoa(), maiusculas);
            case RAZAO_SOCIAL -> texto(c, ctx.razaoSocial(), maiusculas);
            case FANTASIA -> texto(c, ctx.fantasia(), maiusculas);
            case PRODUTO -> texto(c, MassaValores.produto(r), maiusculas);
            case EMAIL -> texto(c, ctx.email(), false);
            case TELEFONE -> texto(c, ctx.telefone(len >= 15), false);
            case CEP -> texto(c, ctx.cep(len >= 9), false);
            case ENDERECO -> texto(c, ctx.endereco(), maiusculas);
            case NUMERO_ENDERECO -> c.numero() ? new Valor(ctx.numeroEnd(), ctx.numeroEnd(), true) : texto(c, ctx.numeroEnd(), false);
            case COMPLEMENTO -> texto(c, "Sala " + (1 + r.nextInt(50)), maiusculas);
            case BAIRRO -> texto(c, ctx.bairro(), maiusculas);
            case CIDADE -> texto(c, ctx.cidade(), maiusculas);
            case UF -> texto(c, ctx.uf(), true);
            case PAIS -> texto(c, "Brasil", maiusculas);
            case IE -> texto(c, "ISENTO", true);
            case DATA, DATA_CADASTRO -> data(c, MassaValores.dataRecente(r, hoje, 365));
            case DATA_NASCIMENTO -> data(c, MassaValores.nascimento(r, hoje));
            case VALOR -> decimal(c, 1, 1000, r);
            case QUANTIDADE -> decimal(c, 1, 100, r);
            case PERCENTUAL -> decimal(c, 0, 30, r);
            case FLAG -> {
                if (c.obrigatoria() && avisados.add(tabela.nome() + "." + c.nome() + ":flag")) {
                    avisos.add(new Aviso(tabela.nome(), c.nome(), c.nome() + " é obrigatória de 1 letra e ficou N: "
                            + "confira os valores aceitos e use uma lista se precisar."));
                }
                yield texto(c, "N", true);
            }
            case EMBALAGEM -> texto(c, EMBALAGENS[r.nextInt(EMBALAGENS.length)], true);
            case CODIGO_SEM_ORIGEM -> {
                if (avisados.add(tabela.nome() + "." + c.nome() + ":cod")) {
                    avisos.add(new Aviso(tabela.nome(), c.nome(), c.nome() + " é obrigatória e parece código de outra tabela: "
                            + "ficou 1. Confira se esse código existe no banco ou defina um valor fixo."));
                }
                yield c.numero() ? new Valor("1", "1", true) : texto(c, "1", false);
            }
            case OBSERVACAO -> texto(c, "Registro de teste", maiusculas);
            case TEXTO -> texto(c, len >= 8 ? "Teste " + (i + 1) : "T" + (i + 1), maiusculas);
            case NUMERO -> c.data() ? data(c, MassaValores.dataRecente(r, hoje, 365))
                    : c.numero() ? decimal(c, 1, 999, r) : texto(c, String.valueOf(1 + r.nextInt(999)), false);
            case SEQUENCIA, REFERENCIA, OMITIR, PADRAO -> Valor.NULL;
        };
    }

    static final String[] EMBALAGENS = {"UN", "CX 12", "FD 6", "PC 1KG", "CX 24", "FD 12", "UN 2L", "SC 5KG"};

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private static Valor data(Coluna c, LocalDate d) {
        if (!c.data()) return texto(c, d.format(BR), false);
        if ("TIMESTAMP".equals(c.tipo())) {
            return new Valor("TO_TIMESTAMP('" + d.format(ISO) + " 00:00:00', 'YYYY-MM-DD HH24:MI:SS')", d.format(BR), true);
        }
        return new Valor("TO_DATE('" + d.format(ISO) + "', 'YYYY-MM-DD')", d.format(BR), true);
    }

    /** Número aleatório entre min e max que cabe em NUMBER(p,s). */
    private static Valor decimal(Coluna c, double min, double max, Random r) {
        if (!c.numero()) {
            String s = String.valueOf((long) (min + r.nextDouble() * (max - min)));
            return texto(c, s, false);
        }
        int casas = c.casasDecimais();
        Integer d = c.digitosInteiros();
        double teto = max;
        if (d != null) teto = Math.min(max, Math.pow(10, d) - 1);
        if (teto < min) teto = min;
        BigDecimal v = BigDecimal.valueOf(min + r.nextDouble() * (teto - min)).setScale(casas, RoundingMode.DOWN);
        String s = v.toPlainString();
        return new Valor(s, s.replace('.', ','), true);
    }

    private static final Pattern NUMERICO = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    private static final Pattern DATA_ISO = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern DATA_BR = Pattern.compile("^(\\d{2})/(\\d{2})/(\\d{4})$");

    /** Valor digitado pela pessoa. "=EXPRESSAO" vai como está (ex.: =SYSDATE, =SEQ_X.NEXTVAL). */
    static Valor fixo(Coluna c, String bruto, Tabela tabela, List<Aviso> avisos, Set<String> avisados) {
        if (bruto == null) return Valor.NULL;
        String v = bruto.trim();
        if (v.startsWith("=") && v.length() > 1) return new Valor(v.substring(1).trim(), v.substring(1).trim(), false);
        if (v.equalsIgnoreCase("NULL")) return Valor.NULL;
        if (c.numero()) {
            String n = v.replace(',', '.');
            if (!NUMERICO.matcher(n).matches()) {
                if (avisados.add(tabela.nome() + "." + c.nome() + ":fixo")) {
                    avisos.add(new Aviso(tabela.nome(), c.nome(), "\"" + v + "\" não é número, e " + c.nome() + " é " + tipoTexto(c) + "."));
                }
                return new Valor(literal(v), v, true);
            }
            return new Valor(n, v, true);
        }
        if (c.data()) {
            var br = DATA_BR.matcher(v);
            String iso = DATA_ISO.matcher(v).matches() ? v : br.matches() ? br.group(3) + "-" + br.group(2) + "-" + br.group(1) : null;
            if (iso != null) return data(c, LocalDate.parse(iso));
            if (avisados.add(tabela.nome() + "." + c.nome() + ":fixo")) {
                avisos.add(new Aviso(tabela.nome(), c.nome(), "Use AAAA-MM-DD ou DD/MM/AAAA para datas (ou =SYSDATE)."));
            }
            return new Valor(literal(v), v, true);
        }
        return texto(c, v, false);
    }

    /** Texto ajustado ao tamanho da coluna (em bytes UTF-8, o caso mais apertado). */
    static Valor texto(Coluna c, String s, boolean maiusculas) {
        String v = maiusculas ? MassaValores.sem(s).toUpperCase(Locale.ROOT) : s;
        Integer len = c.tamanho();
        if (len != null && len > 0) v = cortar(v, len);
        return new Valor(literal(v), v, true);
    }

    static String cortar(String s, int bytes) {
        if (s.getBytes(StandardCharsets.UTF_8).length <= bytes) return s;
        StringBuilder sb = new StringBuilder();
        int usados = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int b = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (usados + b > bytes) break;
            sb.appendCodePoint(cp);
            usados += b;
            i += Character.charCount(cp);
        }
        return sb.toString().stripTrailing();
    }

    static String literal(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    private static final Pattern SIMPLES = Pattern.compile("^[A-Z][A-Z0-9_$#]*$");

    static String identificador(String nome) {
        return SIMPLES.matcher(nome).matches() ? nome : "\"" + nome.replace("\"", "") + "\"";
    }

    // ------------------------------------------------------------------ scripts

    private static final DateTimeFormatter CARIMBO = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private static String escreverInserts(List<Plano> ordem, String esquema, LocalDateTime agora, long semente) {
        StringBuilder sb = new StringBuilder();
        sb.append("-- Massa de dados de teste gerada pelo Portal Tech V&D em ").append(agora.format(CARIMBO)).append(".\n");
        sb.append("-- Use só em banco de teste. Confira antes de rodar; para desfazer, rode o script de limpeza.\n");
        sb.append("-- Ordem (pai antes do filho): ");
        StringJoiner j = new StringJoiner(", ");
        for (Plano p : ordem) j.add(p.tabela.nome() + " (" + p.linhas.size() + ")");
        sb.append(j).append(".\n");
        sb.append("-- Semente ").append(semente).append(": com a mesma semente e as mesmas escolhas, os valores se repetem.\n");
        sb.append("SET DEFINE OFF;\n");
        for (Plano p : ordem) {
            if (p.colunas.isEmpty()) continue;
            sb.append("\n-- ").append(p.tabela.nome()).append(": ").append(p.linhas.size()).append(p.linhas.size() == 1 ? " linha\n" : " linhas\n");
            String cols = String.join(", ", p.colunas.stream().map(c -> identificador(c.nome())).toList());
            String alvo = esquema + identificador(p.tabela.nome());
            for (Map<String, Valor> l : p.linhas) {
                sb.append("INSERT INTO ").append(alvo).append(" (").append(cols).append(") VALUES (");
                StringJoiner vals = new StringJoiner(", ");
                for (Coluna c : p.colunas) vals.add(l.get(c.nome()).sql());
                sb.append(vals).append(");\n");
            }
        }
        sb.append("\nCOMMIT;\n");
        return sb.toString();
    }

    /** DELETE na ordem inversa, pela chave primária, em blocos de até 1.000 (limite do IN no Oracle). */
    private static String escreverLimpeza(List<Plano> ordem, String esquema, List<Aviso> avisos) {
        StringBuilder sb = new StringBuilder();
        sb.append("-- Limpeza da massa de teste: apaga só as linhas geradas, do filho para o pai.\n");
        boolean algum = false;
        for (int k = ordem.size() - 1; k >= 0; k--) {
            Plano p = ordem.get(k);
            List<String> pk = p.tabela.chavePrimaria();
            String alvo = esquema + identificador(p.tabela.nome());
            if (pk.isEmpty()) {
                avisos.add(new Aviso(p.tabela.nome(), null, p.tabela.nome() + " não tem chave primária no DDL: a limpeza dela não foi gerada."));
                continue;
            }
            boolean ok = true;
            List<String> chaves = new ArrayList<>();
            for (Map<String, Valor> l : p.linhas) {
                StringJoiner t = new StringJoiner(", ");
                for (String c : pk) {
                    Valor v = l.get(c);
                    if (v == null || !v.literal() || v == Valor.NULL) { ok = false; break; }
                    t.add(v.sql());
                }
                if (!ok) break;
                chaves.add(pk.size() == 1 ? t.toString() : "(" + t + ")");
            }
            if (!ok) {
                avisos.add(new Aviso(p.tabela.nome(), null, "A chave de " + p.tabela.nome() + " não é um valor conhecido (expressão ou fora do INSERT): a limpeza dela não foi gerada."));
                continue;
            }
            String onde = pk.size() == 1 ? identificador(pk.get(0)) : "(" + String.join(", ", pk.stream().map(MassaGerador::identificador).toList()) + ")";
            Set<String> unicas = new LinkedHashSet<>(chaves);
            List<String> lista = new ArrayList<>(unicas);
            for (int i = 0; i < lista.size(); i += 1000) {
                sb.append("DELETE FROM ").append(alvo).append(" WHERE ").append(onde).append(" IN (")
                        .append(String.join(", ", lista.subList(i, Math.min(lista.size(), i + 1000)))).append(");\n");
                algum = true;
            }
        }
        if (!algum) return "";
        sb.append("COMMIT;\n");
        return sb.toString();
    }
}
