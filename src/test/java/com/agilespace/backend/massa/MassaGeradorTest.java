package com.agilespace.backend.massa;

import com.agilespace.backend.massa.MassaGerador.Opcoes;
import com.agilespace.backend.massa.MassaGerador.PedidoTabela;
import com.agilespace.backend.massa.MassaGerador.Regra;
import com.agilespace.backend.massa.MassaGerador.Resultado;
import com.agilespace.backend.massa.MassaModelo.Coluna;
import com.agilespace.backend.massa.MassaModelo.Tabela;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * O DDL abaixo é um EXEMPLO no formato do DBMS_METADATA.GET_DDL, com nomes no estilo do WinThor; as colunas são
 * ilustrativas (não é o esquema real). Serve para provar leitura, ordem, ligações, tamanhos e scripts.
 */
@DisplayName("Massa de dados por DDL (Oracle)")
class MassaGeradorTest {

    static final LocalDateTime AGORA = LocalDateTime.of(2026, 12, 17, 10, 30);

    static final String DDL = """
            -- exemplo
              CREATE TABLE "WINTHOR"."PCFORNEC"
               (	"CODFORNEC" NUMBER(6,0) NOT NULL ENABLE,
            	"FORNECEDOR" VARCHAR2(60 BYTE) NOT NULL ENABLE,
            	"FANTASIA" VARCHAR2(40 BYTE),
            	"CGC" VARCHAR2(18 BYTE),
            	"EMAIL" VARCHAR2(100 BYTE),
            	 CONSTRAINT "PK_PCFORNEC" PRIMARY KEY ("CODFORNEC")
              USING INDEX PCTFREE 10 INITRANS 2 MAXTRANS 255 COMPUTE STATISTICS
              TABLESPACE "TS_DADOS"  ENABLE
               ) SEGMENT CREATION IMMEDIATE
              PCTFREE 10 PCTUSED 40 INITRANS 1 MAXTRANS 255 NOCOMPRESS LOGGING
              TABLESPACE "TS_DADOS" ;

              CREATE TABLE "WINTHOR"."PCCLIENT"
               (	"CODCLI" NUMBER(6,0) NOT NULL ENABLE,
            	"CLIENTE" VARCHAR2(60 BYTE) NOT NULL ENABLE,
            	"CGCENT" VARCHAR2(18 BYTE),
            	"TIPOFJ" VARCHAR2(1 BYTE) NOT NULL ENABLE,
            	"ENDERENT" VARCHAR2(40 BYTE),
            	"BAIRROENT" VARCHAR2(20 BYTE),
            	"MUNICENT" VARCHAR2(15 BYTE),
            	"ESTENT" VARCHAR2(2 BYTE),
            	"CEPENT" VARCHAR2(9 BYTE),
            	"TELENT" VARCHAR2(13 BYTE),
            	"EMAIL" VARCHAR2(100 BYTE),
            	"DTCADASTRO" DATE DEFAULT SYSDATE,
            	"DTEXCLUSAO" DATE,
            	"BLOQUEIO" VARCHAR2(1 BYTE) DEFAULT 'N' NOT NULL ENABLE,
            	"CODPRACA" NUMBER(4,0) NOT NULL ENABLE,
            	"LIMCRED" NUMBER(12,2),
            	"OBS" VARCHAR2(200 BYTE),
            	 CONSTRAINT "PK_PCCLIENT" PRIMARY KEY ("CODCLI") USING INDEX ENABLE,
            	 CONSTRAINT "CK_PCCLIENT_TIPOFJ" CHECK (TIPOFJ IN ('F','J')) ENABLE
               ) ;
              COMMENT ON COLUMN "WINTHOR"."PCCLIENT"."CGCENT" IS 'CPF ou CNPJ do cliente';

              CREATE TABLE "WINTHOR"."PCPRODUT"
               (	"CODPROD" NUMBER(6,0) NOT NULL ENABLE,
            	"DESCRICAO" VARCHAR2(40 BYTE) NOT NULL ENABLE,
            	"EMBALAGEM" VARCHAR2(12 BYTE) NOT NULL ENABLE,
            	"CODFORNEC" NUMBER(6,0),
            	"PVENDA" NUMBER(12,4),
            	"FOTO" BLOB,
            	 CONSTRAINT "PK_PCPRODUT" PRIMARY KEY ("CODPROD") ENABLE
               ) ;

              CREATE TABLE "WINTHOR"."PCPEDC"
               (	"NUMPED" NUMBER(10,0) NOT NULL ENABLE,
            	"DATA" DATE NOT NULL ENABLE,
            	"CODCLI" NUMBER(6,0) NOT NULL ENABLE,
            	"CODFILIAL" VARCHAR2(2 BYTE) NOT NULL ENABLE,
            	"VLTOTAL" NUMBER(12,2),
            	"POSICAO" VARCHAR2(1 BYTE) NOT NULL ENABLE,
            	 CONSTRAINT "PK_PCPEDC" PRIMARY KEY ("NUMPED") ENABLE
               ) ;

              CREATE TABLE "WINTHOR"."PCPEDI"
               (	"NUMPED" NUMBER(10,0) NOT NULL ENABLE,
            	"CODPROD" NUMBER(6,0) NOT NULL ENABLE,
            	"NUMSEQ" NUMBER(4,0) NOT NULL ENABLE,
            	"QT" NUMBER(10,3) NOT NULL ENABLE,
            	"PVENDA" NUMBER(12,4) NOT NULL ENABLE,
            	 CONSTRAINT "PK_PCPEDI" PRIMARY KEY ("NUMPED", "CODPROD", "NUMSEQ") ENABLE
               ) ;
              ALTER TABLE "WINTHOR"."PCPEDI" ADD CONSTRAINT "FK_PCPEDI_PEDC" FOREIGN KEY ("NUMPED")
            	  REFERENCES "WINTHOR"."PCPEDC" ("NUMPED") ENABLE;
            """;

    static DdlParser.Resultado lido() {
        return DdlParser.ler(DDL);
    }

    static Tabela tabela(String nome) {
        return lido().tabelas().stream().filter(t -> t.nome().equals(nome)).findFirst().orElseThrow();
    }

    static Resultado gerar(List<PedidoTabela> pedidos, Opcoes o) {
        return MassaGerador.gerar(lido(), pedidos, o, AGORA);
    }

    static PedidoTabela pt(String nome, int qtd) {
        return new PedidoTabela(nome, qtd, null);
    }

    static PedidoTabela pt(String nome, int qtd, Map<String, Regra> regras) {
        return new PedidoTabela(nome, qtd, regras);
    }

    static Opcoes semente(long s) {
        return new Opcoes("RECONHECIDAS", null, true, s);
    }

    /** INSERTs de uma tabela como lista de mapas coluna -> literal. */
    static List<Map<String, String>> linhas(String sql, String tabela) {
        List<Map<String, String>> out = new ArrayList<>();
        Matcher m = Pattern.compile("INSERT INTO (?:\\w+\\.)?" + tabela + " \\(([^)]*)\\) VALUES \\((.*)\\);").matcher(sql);
        while (m.find()) {
            String[] cols = m.group(1).split(", ");
            List<String> vals = valores(m.group(2));
            Map<String, String> l = new LinkedHashMap<>();
            for (int i = 0; i < cols.length; i++) l.put(cols[i], vals.get(i));
            out.add(l);
        }
        return out;
    }

    /** Divide "1, 'a, b', TO_DATE('x', 'y')" respeitando aspas e parênteses. */
    static List<String> valores(String s) {
        List<String> out = new ArrayList<>();
        int nivel = 0, ini = 0;
        boolean aspas = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') aspas = !aspas;
            else if (!aspas && c == '(') nivel++;
            else if (!aspas && c == ')') nivel--;
            else if (!aspas && nivel == 0 && c == ',' && i + 1 < s.length() && s.charAt(i + 1) == ' ') {
                out.add(s.substring(ini, i));
                ini = i + 2;
            }
        }
        out.add(s.substring(ini));
        return out;
    }

    static String sem(String literal) {
        return literal.startsWith("'") ? literal.substring(1, literal.length() - 1).replace("''", "'") : literal;
    }

    // ================================================================== leitura do DDL

    @Nested
    @DisplayName("Leitura do DDL")
    class Leitura {

        @Test
        @DisplayName("Formato do DBMS_METADATA: esquema e aspas somem, tipos, tamanhos, obrigatórias, padrão e PK")
        void dbmsMetadata() {
            DdlParser.Resultado r = lido();
            assertEquals(List.of("PCFORNEC", "PCCLIENT", "PCPRODUT", "PCPEDC", "PCPEDI"), r.tabelas().stream().map(Tabela::nome).toList());
            assertTrue(r.avisos().isEmpty(), r.avisos().toString());

            Tabela c = tabela("PCCLIENT");
            assertEquals(List.of("CODCLI"), c.chavePrimaria());
            assertEquals(17, c.colunas().size(), "constraints não viram coluna");
            Coluna cod = c.coluna("CODCLI");
            assertEquals("NUMBER", cod.tipo());
            assertEquals(6, cod.precisao());
            assertEquals(0, cod.escala());
            assertTrue(cod.obrigatoria());
            assertEquals(60, c.coluna("CLIENTE").tamanho());
            assertFalse(c.coluna("CGCENT").obrigatoria());
            assertEquals("SYSDATE", c.coluna("DTCADASTRO").padrao());
            assertEquals("'N'", c.coluna("BLOQUEIO").padrao());
            assertTrue(c.coluna("BLOQUEIO").obrigatoria());
            assertEquals(2, c.coluna("LIMCRED").escala());
            assertEquals("CPF ou CNPJ do cliente", c.coluna("CGCENT").comentario());
            assertEquals(List.of("F", "J"), c.coluna("TIPOFJ").permitidos());
        }

        @Test
        @DisplayName("ALTER TABLE ... FOREIGN KEY e PK composta")
        void alterFk() {
            Tabela i = tabela("PCPEDI");
            assertEquals(List.of("NUMPED", "CODPROD", "NUMSEQ"), i.chavePrimaria());
            assertEquals(1, i.chavesEstrangeiras().size());
            var fk = i.chavesEstrangeiras().get(0);
            assertEquals(List.of("NUMPED"), fk.colunas());
            assertEquals("PCPEDC", fk.tabelaRef());
            assertEquals(List.of("NUMPED"), fk.colunasRef());
        }

        @Test
        @DisplayName("DDL simples sem aspas, FK e PK na linha, DEFAULT com parênteses, vírgula dentro de texto e comentários")
        void simples() {
            String ddl = """
                    /* tabelas de teste */
                    create table filial (codigo varchar2(2) primary key, nome varchar2(30) default 'Matriz, SP' not null);
                    CREATE TABLE venda (
                      id number(8) primary key, -- chave
                      filial varchar2(2) not null references filial,
                      emissao date default to_date('2026-01-01', 'YYYY-MM-DD') not null,
                      tipo char(1) check (tipo in ('A','B')),
                      total number(10,2)
                    );
                    ALTER TABLE venda MODIFY (total NOT NULL ENABLE);
                    """;
            DdlParser.Resultado r = DdlParser.ler(ddl);
            assertTrue(r.avisos().isEmpty(), r.avisos().toString());
            Tabela f = r.tabelas().get(0);
            assertEquals("FILIAL", f.nome());
            assertEquals(List.of("CODIGO"), f.chavePrimaria());
            assertEquals("'Matriz, SP'", f.coluna("NOME").padrao());
            assertTrue(f.coluna("NOME").obrigatoria());
            Tabela v = r.tabelas().get(1);
            assertEquals(5, v.colunas().size());
            assertEquals("FILIAL", v.chavesEstrangeiras().get(0).tabelaRef());
            assertEquals(List.of("CODIGO"), v.chavesEstrangeiras().get(0).colunasRef(), "REFERENCES sem coluna aponta para a PK");
            assertEquals("to_date('2026-01-01', 'YYYY-MM-DD')", v.coluna("EMISSAO").padrao());
            assertEquals(1, v.coluna("TIPO").tamanho());
            assertEquals(List.of("A", "B"), v.coluna("TIPO").permitidos());
            assertTrue(v.coluna("TOTAL").obrigatoria(), "MODIFY NOT NULL");
        }

        @Test
        @DisplayName("Resultado colado da consulta ao dicionário (com PK e FK)")
        void tabular() {
            String txt = "TABLE_NAME\tCOLUMN_NAME\tDATA_TYPE\tDATA_LENGTH\tDATA_PRECISION\tDATA_SCALE\tNULLABLE\tPK\tFK\n"
                    + "PCPEDC\tNUMPED\tNUMBER\t22\t10\t0\tN\tS\t(null)\n"
                    + "PCPEDC\tCODCLI\tNUMBER\t22\t6\t0\tN\t\tPCCLIENT.CODCLI\n"
                    + "PCPEDC\tOBS\tVARCHAR2\t80\t\t\tY\t\t\n";
            DdlParser.Resultado r = DdlParser.ler(txt);
            Tabela t = r.tabelas().get(0);
            assertEquals(List.of("NUMPED"), t.chavePrimaria());
            assertEquals(10, t.coluna("NUMPED").precisao());
            assertNull(t.coluna("NUMPED").tamanho(), "DATA_LENGTH de NUMBER não é tamanho de texto");
            assertEquals(80, t.coluna("OBS").tamanho());
            assertFalse(t.coluna("OBS").obrigatoria());
            assertEquals("PCCLIENT", t.chavesEstrangeiras().get(0).tabelaRef());
        }

        @Test
        @DisplayName("Parêntese sem fechar e texto sem CREATE TABLE viram aviso, sem exceção")
        void avisos() {
            assertFalse(DdlParser.ler("CREATE TABLE X (A NUMBER(3)").avisos().isEmpty());
            DdlParser.Resultado r = DdlParser.ler("SELECT 1 FROM DUAL");
            assertTrue(r.tabelas().isEmpty());
            assertTrue(r.avisos().get(0).texto().contains("CREATE TABLE"));
        }
    }

    // ================================================================== sugestões

    @Nested
    @DisplayName("Como cada coluna é preenchida")
    class Sugestoes {

        Map<String, String> sugestoes(String tabela) {
            var a = MassaGerador.analisar(lido(), null);
            var t = a.tabelas().stream().filter(x -> x.nome().equals(tabela)).findFirst().orElseThrow();
            Map<String, String> m = new LinkedHashMap<>();
            for (var c : t.colunas()) m.put(c.nome(), c.sugestao());
            return m;
        }

        @Test
        @DisplayName("Pelo nome, tipo, CHECK e padrão")
        void pelaColuna() {
            Map<String, String> s = sugestoes("PCCLIENT");
            assertEquals("SEQUENCIA", s.get("CODCLI"));
            assertEquals("NOME_PESSOA", s.get("CLIENTE"));
            assertEquals("CNPJ", s.get("CGCENT"));
            assertEquals("PERMITIDOS", s.get("TIPOFJ"));
            assertEquals("ENDERECO", s.get("ENDERENT"));
            assertEquals("BAIRRO", s.get("BAIRROENT"));
            assertEquals("CIDADE", s.get("MUNICENT"));
            assertEquals("UF", s.get("ESTENT"));
            assertEquals("CEP", s.get("CEPENT"));
            assertEquals("TELEFONE", s.get("TELENT"));
            assertEquals("EMAIL", s.get("EMAIL"));
            assertEquals("PADRAO", s.get("DTCADASTRO"));
            assertEquals("DATA", s.get("DTEXCLUSAO"));
            assertEquals("PADRAO", s.get("BLOQUEIO"));
            assertEquals("CODIGO_SEM_ORIGEM", s.get("CODPRACA"));
            assertEquals("VALOR", s.get("LIMCRED"));
            assertEquals("RAZAO_SOCIAL", sugestoes("PCFORNEC").get("FORNECEDOR"));
            assertEquals("PRODUTO", sugestoes("PCPRODUT").get("DESCRICAO"));
            assertEquals("OMITIR", sugestoes("PCPRODUT").get("FOTO"));
        }

        @Test
        @DisplayName("Ligação não declarada é deduzida pelo nome da chave de outra tabela")
        void inferida() {
            var a = MassaGerador.analisar(lido(), null);
            var pedc = a.tabelas().stream().filter(x -> x.nome().equals("PCPEDC")).findFirst().orElseThrow();
            var codcli = pedc.colunas().stream().filter(c -> c.nome().equals("CODCLI")).findFirst().orElseThrow();
            assertEquals("REFERENCIA", codcli.sugestao());
            assertEquals("PCCLIENT.CODCLI", codcli.referencia());
            assertTrue(codcli.referenciaInferida());
            var pedi = a.tabelas().stream().filter(x -> x.nome().equals("PCPEDI")).findFirst().orElseThrow();
            var numped = pedi.colunas().stream().filter(c -> c.nome().equals("NUMPED")).findFirst().orElseThrow();
            assertFalse(numped.referenciaInferida(), "FK declarada");
            assertEquals("SEQUENCIA", pedi.colunas().stream().filter(c -> c.nome().equals("NUMSEQ")).findFirst().orElseThrow().sugestao());
        }

        @Test
        @DisplayName("Opcionais: datas como DTEXCLUSAO não entram sozinhas (mudariam o sentido do registro)")
        void opcionaisSeguros() {
            var a = MassaGerador.analisar(lido(), null);
            var cli = a.tabelas().stream().filter(x -> x.nome().equals("PCCLIENT")).findFirst().orElseThrow();
            Map<String, Boolean> inc = new HashMap<>();
            for (var c : cli.colunas()) inc.put(c.nome(), c.incluida());
            assertTrue(inc.get("CGCENT"));
            assertTrue(inc.get("EMAIL"));
            assertFalse(inc.get("DTEXCLUSAO"));
            assertFalse(inc.get("LIMCRED"));
            assertFalse(inc.get("OBS"));
            assertFalse(inc.get("BLOQUEIO"), "tem padrão: o banco preenche");
        }
    }

    // ================================================================== geração

    @Nested
    @DisplayName("Geração")
    class Geracao {

        Resultado lote() {
            return gerar(List.of(pt("PCPEDI", 30), pt("PCPEDC", 10), pt("PCCLIENT", 8), pt("PCPRODUT", 20), pt("PCFORNEC", 5)), semente(42));
        }

        @Test
        @DisplayName("Pai antes do filho, mesmo pedindo na ordem errada")
        void ordem() {
            Resultado r = lote();
            List<String> ordem = r.ordem().stream().map(MassaGerador.Resumo::tabela).toList();
            assertTrue(ordem.indexOf("PCCLIENT") < ordem.indexOf("PCPEDC"));
            assertTrue(ordem.indexOf("PCPEDC") < ordem.indexOf("PCPEDI"));
            assertTrue(ordem.indexOf("PCPRODUT") < ordem.indexOf("PCPEDI"));
            assertTrue(ordem.indexOf("PCFORNEC") < ordem.indexOf("PCPRODUT"), "CODFORNEC opcional mas ligado pelo nome");
            assertTrue(r.sql().indexOf("INSERT INTO PCCLIENT") < r.sql().indexOf("INSERT INTO PCPEDC"));
        }

        @Test
        @DisplayName("Filhos usam as chaves geradas dos pais; itens do mesmo pedido têm produtos diferentes")
        void ligacoes() {
            Resultado r = lote();
            Set<String> clientes = new HashSet<>(), pedidos = new HashSet<>(), produtos = new HashSet<>();
            linhas(r.sql(), "PCCLIENT").forEach(l -> clientes.add(l.get("CODCLI")));
            linhas(r.sql(), "PCPEDC").forEach(l -> pedidos.add(l.get("NUMPED")));
            linhas(r.sql(), "PCPRODUT").forEach(l -> produtos.add(l.get("CODPROD")));
            assertEquals(8, clientes.size());
            assertTrue(clientes.contains("900001") && clientes.contains("900008"), clientes.toString());
            for (var l : linhas(r.sql(), "PCPEDC")) assertTrue(clientes.contains(l.get("CODCLI")), l.toString());
            Map<String, Set<String>> prodPorPedido = new HashMap<>();
            Set<String> chaves = new HashSet<>();
            for (var l : linhas(r.sql(), "PCPEDI")) {
                assertTrue(pedidos.contains(l.get("NUMPED")));
                assertTrue(produtos.contains(l.get("CODPROD")));
                assertTrue(prodPorPedido.computeIfAbsent(l.get("NUMPED"), k -> new HashSet<>()).add(l.get("CODPROD")),
                        "produto repetido no pedido " + l.get("NUMPED"));
                assertTrue(chaves.add(l.get("NUMPED") + "|" + l.get("CODPROD") + "|" + l.get("NUMSEQ")), "chave primária repetida");
            }
            assertEquals(10, prodPorPedido.size(), "todo pedido recebe itens");
        }

        @Test
        @DisplayName("Valores cabem nas colunas e documentos são válidos")
        void valores() {
            Resultado r = lote();
            for (var l : linhas(r.sql(), "PCCLIENT")) {
                String cgc = sem(l.get("CGCENT"));
                assertEquals(18, cgc.length(), cgc);
                assertTrue(MassaValores.cnpjValido(cgc), cgc);
                assertTrue(List.of("'F'", "'J'").contains(l.get("TIPOFJ")));
                assertTrue(sem(l.get("CLIENTE")).length() <= 60);
                assertEquals(sem(l.get("CLIENTE")), sem(l.get("CLIENTE")).toUpperCase(Locale.ROOT), "maiúsculas por padrão");
                assertTrue(sem(l.get("MUNICENT")).length() <= 15);
                assertEquals(2, sem(l.get("ESTENT")).length());
                assertTrue(sem(l.get("TELENT")).length() <= 13);
                assertEquals("1", l.get("CODPRACA"));
                assertFalse(l.containsKey("DTCADASTRO"), "padrão do banco: fora do INSERT");
                assertFalse(l.containsKey("DTEXCLUSAO"));
            }
            for (var l : linhas(r.sql(), "PCPEDI")) {
                assertTrue(l.get("QT").matches("\\d{1,7}\\.\\d{3}"), l.get("QT"));
                assertTrue(l.get("PVENDA").matches("\\d{1,8}\\.\\d{4}"), l.get("PVENDA"));
            }
            for (var l : linhas(r.sql(), "PCPEDC")) assertTrue(l.get("DATA").startsWith("TO_DATE('20"), l.get("DATA"));
            for (var l : linhas(r.sql(), "PCPRODUT")) assertFalse(l.containsKey("FOTO"));
        }

        @Test
        @DisplayName("Avisos: código obrigatório sem origem e chave de tabela fora do lote")
        void avisos() {
            Resultado r = gerar(List.of(pt("PCPEDC", 3)), semente(1));
            List<String> textos = r.avisos().stream().map(a -> a.tabela() + "." + a.coluna() + ": " + a.texto()).toList();
            assertTrue(textos.stream().anyMatch(t -> t.startsWith("PCPEDC.CODCLI") && t.contains("ficou 1")), textos.toString());
            assertEquals("1", linhas(r.sql(), "PCPEDC").get(0).get("CODCLI"));
        }

        @Test
        @DisplayName("Código de texto de outra tabela vira '1' com aviso; embalagem tem cara de embalagem; flag obrigatória avisa")
        void codigosEFlags() {
            Resultado r = lote();
            for (var l : linhas(r.sql(), "PCPEDC")) assertEquals("'1'", l.get("CODFILIAL"));
            for (var l : linhas(r.sql(), "PCPRODUT")) {
                assertTrue(Arrays.asList(MassaGerador.EMBALAGENS).contains(sem(l.get("EMBALAGEM"))), l.get("EMBALAGEM"));
            }
            assertTrue(r.avisos().stream().anyMatch(a -> "CODFILIAL".equals(a.coluna())));
            assertTrue(r.avisos().stream().anyMatch(a -> "POSICAO".equals(a.coluna()) && a.texto().contains("ficou N")));
        }

        @Test
        @DisplayName("Variedade: 30 clientes não saem todos com o mesmo nome, rua ou cidade")
        void variedade() {
            var l = linhas(gerar(List.of(pt("PCCLIENT", 30)), semente(42)).sql(), "PCCLIENT");
            assertTrue(l.stream().map(x -> x.get("CLIENTE")).distinct().count() >= 20);
            assertTrue(l.stream().map(x -> x.get("ENDERENT")).distinct().count() >= 5);
            assertTrue(l.stream().map(x -> x.get("MUNICENT")).distinct().count() >= 6);
            assertTrue(l.stream().map(x -> x.get("CGCENT")).distinct().count() == 30);
        }

        @Test
        @DisplayName("Mesma semente repete o script; outra semente muda")
        void mesmaSemente() {
            Resultado a = lote();
            Resultado b = lote();
            assertEquals(a.sql(), b.sql());
            assertEquals(42, a.semente());
            assertNotEquals(a.sql(), gerar(List.of(pt("PCPEDI", 30), pt("PCPEDC", 10), pt("PCCLIENT", 8), pt("PCPRODUT", 20), pt("PCFORNEC", 5)), semente(43)).sql());
        }

        @Test
        @DisplayName("Cabeçalho, SET DEFINE OFF, esquema e COMMIT")
        void script() {
            Resultado r = gerar(List.of(pt("PCFORNEC", 2)), new Opcoes("RECONHECIDAS", "winthor", true, 7L));
            assertTrue(r.sql().startsWith("-- Massa de dados de teste gerada pelo Portal Tech V&D em 17/12/2026 10:30."));
            assertTrue(r.sql().contains("\nSET DEFINE OFF;\n"));
            assertTrue(r.sql().contains("INSERT INTO WINTHOR.PCFORNEC (CODFORNEC, FORNECEDOR, FANTASIA, CGC, EMAIL) VALUES (900001, "));
            assertTrue(r.sql().stripTrailing().endsWith("COMMIT;"));
            assertTrue(r.limpeza().contains("DELETE FROM WINTHOR.PCFORNEC WHERE CODFORNEC IN (900001, 900002);"));
        }

        @Test
        @DisplayName("Limpeza do filho para o pai, com chave composta")
        void limpeza() {
            Resultado r = lote();
            String l = r.limpeza();
            assertTrue(l.indexOf("DELETE FROM PCPEDI") < l.indexOf("DELETE FROM PCPEDC"));
            assertTrue(l.indexOf("DELETE FROM PCPEDC") < l.indexOf("DELETE FROM PCCLIENT"));
            assertTrue(l.contains("DELETE FROM PCPEDI WHERE (NUMPED, CODPROD, NUMSEQ) IN (("), l);
            assertTrue(l.stripTrailing().endsWith("COMMIT;"));
        }

        @Test
        @DisplayName("Modos de colunas: só obrigatórias e todas")
        void modos() {
            var so = linhas(gerar(List.of(pt("PCCLIENT", 1)), new Opcoes("OBRIGATORIAS", null, true, 1L)).sql(), "PCCLIENT").get(0);
            assertEquals(Set.of("CODCLI", "CLIENTE", "TIPOFJ", "CODPRACA"), so.keySet());
            var todas = linhas(gerar(List.of(pt("PCCLIENT", 1)), new Opcoes("TODAS", null, true, 1L)).sql(), "PCCLIENT").get(0);
            assertTrue(todas.containsKey("DTEXCLUSAO") && todas.containsKey("OBS") && todas.containsKey("LIMCRED"));
            assertFalse(todas.containsKey("BLOQUEIO"), "padrão do banco continua fora");
        }

        @Test
        @DisplayName("Sem maiúsculas: mantém o texto como gerado")
        void semMaiusculas() {
            var l = linhas(gerar(List.of(pt("PCCLIENT", 3)), new Opcoes("RECONHECIDAS", null, false, 5L)).sql(), "PCCLIENT");
            assertTrue(l.stream().anyMatch(x -> !sem(x.get("CLIENTE")).equals(sem(x.get("CLIENTE")).toUpperCase(Locale.ROOT))));
        }
    }

    // ================================================================== regras explícitas

    @Nested
    @DisplayName("Regras escolhidas pela pessoa")
    class Regras {

        static Regra r(String tipo) {
            return new Regra(tipo, null, null, null, null, null);
        }

        @Test
        @DisplayName("Fixo, lista, sequência com início e passo, expressão e aspas escapadas")
        void regras() {
            Map<String, Regra> regras = new HashMap<>();
            regras.put("CODPRACA", new Regra("FIXO", "12", null, null, null, null));
            regras.put("CLIENTE", new Regra("FIXO", "D'Avila Teste", null, null, null, null));
            regras.put("TIPOFJ", new Regra("LISTA", null, List.of("J", "F"), null, null, null));
            regras.put("CODCLI", new Regra("SEQUENCIA", null, null, 500L, 10L, null));
            regras.put("DTCADASTRO", new Regra("FIXO", "=SYSDATE", null, null, null, null));
            regras.put("OBS", new Regra("FIXO", "01/02/2026", null, null, null, null));
            var l = linhas(gerar(List.of(pt("PCCLIENT", 3, regras)), semente(3)).sql(), "PCCLIENT");
            assertEquals(List.of("500", "510", "520"), l.stream().map(x -> x.get("CODCLI")).toList());
            assertEquals("12", l.get(0).get("CODPRACA"));
            assertEquals("'D''Avila Teste'", l.get(0).get("CLIENTE"));
            assertEquals(List.of("'J'", "'F'", "'J'"), l.stream().map(x -> x.get("TIPOFJ")).toList());
            assertEquals("SYSDATE", l.get(0).get("DTCADASTRO"));
            assertEquals("'01/02/2026'", l.get(0).get("OBS"), "texto fica como digitado");
        }

        @Test
        @DisplayName("Data fixa em DD/MM/AAAA vira TO_DATE; número inválido avisa")
        void fixosTipados() {
            Map<String, Regra> regras = Map.of(
                    "DATA", new Regra("FIXO", "15/03/2026", null, null, null, null),
                    "CODCLI", new Regra("FIXO", "abc", null, null, null, null));
            Resultado res = gerar(List.of(pt("PCPEDC", 1, regras)), semente(1));
            var l = linhas(res.sql(), "PCPEDC").get(0);
            assertEquals("TO_DATE('2026-03-15', 'YYYY-MM-DD')", l.get("DATA"));
            assertTrue(res.avisos().stream().anyMatch(a -> "CODCLI".equals(a.coluna()) && a.texto().contains("não é número")));
        }

        @Test
        @DisplayName("Nulo em obrigatória e omitir obrigatória sem padrão avisam")
        void avisosDeRegra() {
            Resultado res = gerar(List.of(pt("PCCLIENT", 1, Map.of("CLIENTE", r("NULO"), "CODPRACA", r("OMITIR")))), semente(1));
            List<String> textos = res.avisos().stream().map(MassaModelo.Aviso::texto).toList();
            assertTrue(textos.stream().anyMatch(t -> t.startsWith("CLIENTE é obrigatória e está como nulo")), textos.toString());
            assertTrue(textos.stream().anyMatch(t -> t.startsWith("CODPRACA é obrigatória e ficou fora")), textos.toString());
            assertFalse(linhas(res.sql(), "PCCLIENT").get(0).containsKey("CODPRACA"));
        }

        @Test
        @DisplayName("Referência manual para uma ligação que não está declarada nem tem o mesmo nome")
        void referenciaManual() {
            Map<String, Regra> regras = Map.of("CODPRACA", new Regra("REFERENCIA", null, null, null, null, "PCFORNEC.CODFORNEC"));
            Resultado res = gerar(List.of(pt("PCCLIENT", 4, regras), pt("PCFORNEC", 2)), semente(1));
            assertEquals("PCFORNEC", res.ordem().get(0).tabela());
            var cods = linhas(res.sql(), "PCCLIENT").stream().map(x -> x.get("CODPRACA")).toList();
            assertEquals(List.of("900001", "900002", "900001", "900002"), cods);
        }

        @Test
        @DisplayName("Chave por expressão: a limpeza daquela tabela não é gerada e avisa")
        void chaveExpressao() {
            Resultado res = gerar(List.of(pt("PCFORNEC", 2, Map.of("CODFORNEC", new Regra("FIXO", "=SEQ_FORNEC.NEXTVAL", null, null, null, null)))), semente(1));
            assertTrue(res.sql().contains("VALUES (SEQ_FORNEC.NEXTVAL, "));
            assertEquals("", res.limpeza());
            assertTrue(res.avisos().stream().anyMatch(a -> a.texto().contains("limpeza dela não foi gerada")));
        }

        @Test
        @DisplayName("Tabela pedida que não está no DDL vira aviso")
        void tabelaInexistente() {
            Resultado res = gerar(List.of(pt("PCNAOEXISTE", 1), pt("PCFORNEC", 1)), semente(1));
            assertEquals(1, res.ordem().size());
            assertTrue(res.avisos().stream().anyMatch(a -> a.texto().contains("PCNAOEXISTE não está no DDL")));
        }
    }

    // ================================================================== tamanhos e documentos

    @Nested
    @DisplayName("Tamanhos e documentos")
    class Tamanhos {

        static Coluna col(String nome, String tipo, Integer tam, Integer p, Integer s) {
            return new Coluna(nome, tipo, tam, p, s, true, null, null, List.of());
        }

        @Test
        @DisplayName("Corte por bytes UTF-8 não quebra acento")
        void corte() {
            assertEquals("Joã", MassaGerador.cortar("João Silva", 4));
            assertEquals("Jo", MassaGerador.cortar("João", 3));
        }

        @Test
        @DisplayName("CPF e CNPJ válidos, com e sem máscara")
        void documentos() {
            Random r = new Random(9);
            for (int i = 0; i < 200; i++) {
                String cpf = MassaValores.cpf(r, i % 2 == 0);
                String cnpj = MassaValores.cnpj(r, i % 2 == 0);
                assertTrue(MassaValores.cpfValido(cpf), cpf);
                assertTrue(MassaValores.cnpjValido(cnpj), cnpj);
            }
            assertTrue(MassaValores.cpfValido("529.982.247-25"));
            assertFalse(MassaValores.cpfValido("111.111.111-11"));
            assertTrue(MassaValores.cnpjValido("11.222.333/0001-81"));
        }

        @Test
        @DisplayName("Início da sequência cabe na coluna")
        void inicio() {
            assertEquals(900001, MassaGerador.inicioPadrao(col("C", "NUMBER", null, 6, 0), 10));
            assertEquals(9001, MassaGerador.inicioPadrao(col("C", "NUMBER", null, 4, 0), 10));
            assertEquals(9000, MassaGerador.inicioPadrao(col("C", "NUMBER", null, 4, 0), 1000));
            assertEquals(1, MassaGerador.inicioPadrao(col("C", "NUMBER", null, 2, 0), 10));
            assertEquals(900001, MassaGerador.inicioPadrao(col("C", "NUMBER", null, null, null), 10));
        }

        @Test
        @DisplayName("CNPJ sem máscara quando a coluna tem 14")
        void cnpjSemMascara() {
            String ddl = "CREATE TABLE F (COD NUMBER(4) PRIMARY KEY, CNPJ VARCHAR2(14) NOT NULL);";
            Resultado r = MassaGerador.gerar(DdlParser.ler(ddl), List.of(new PedidoTabela("F", 5, null)), semente(2), AGORA);
            for (var l : linhas(r.sql(), "F")) {
                String v = sem(l.get("CNPJ"));
                assertTrue(v.matches("\\d{14}"), v);
                assertTrue(MassaValores.cnpjValido(v));
            }
        }
    }

    // ================================================================== serviço

    @Nested
    @DisplayName("Limites do serviço")
    class Servico {

        MassaService service = new MassaService(Clock.fixed(Instant.parse("2026-12-17T13:30:00Z"), ZoneId.of("America/Sao_Paulo")));

        @Test
        @DisplayName("Recusa DDL vazio, quantidade fora do limite, esquema e modo inválidos")
        void limites() {
            assertThrows(IllegalArgumentException.class, () -> service.analisar(" ", null));
            assertThrows(IllegalArgumentException.class, () -> service.gerar(new MassaService.Pedido(DDL, List.of(pt("PCCLIENT", 1001)), null)));
            assertThrows(IllegalArgumentException.class, () -> service.gerar(new MassaService.Pedido(DDL, List.of(pt("PCCLIENT", 1)),
                    new Opcoes(null, "WINTHOR; DROP TABLE X", null, null))));
            assertThrows(IllegalArgumentException.class, () -> service.gerar(new MassaService.Pedido(DDL, List.of(pt("PCCLIENT", 1)),
                    new Opcoes("QUALQUER", null, null, null))));
            assertThrows(IllegalArgumentException.class, () -> service.gerar(new MassaService.Pedido("x".repeat(MassaService.MAX_DDL + 1), null, null)));
        }

        @Test
        @DisplayName("Sem tabelas escolhidas: gera todas com 10 linhas, com o horário de São Paulo no cabeçalho")
        void padrao() {
            Resultado r = service.gerar(new MassaService.Pedido(DDL, null, null));
            assertEquals(5, r.ordem().size());
            assertTrue(r.ordem().stream().allMatch(x -> x.linhas() == 10));
            assertTrue(r.sql().contains("em 17/12/2026 10:30."));
        }

        @Test
        @DisplayName("1.000 linhas por tabela passam")
        void milLinhas() {
            Resultado r = service.gerar(new MassaService.Pedido(DDL, List.of(pt("PCCLIENT", 1000)), new Opcoes(null, null, null, 1L)));
            assertEquals(1000, linhas(r.sql(), "PCCLIENT").size());
            assertEquals(1000, new HashSet<>(linhas(r.sql(), "PCCLIENT").stream().map(x -> x.get("CODCLI")).toList()).size());
        }
    }
}
