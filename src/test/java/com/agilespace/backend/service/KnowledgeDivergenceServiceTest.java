package com.agilespace.backend.service;

import com.agilespace.backend.domain.KnowledgeDocRelation;
import com.agilespace.backend.domain.KnowledgeDocument;
import com.agilespace.backend.dto.KnowledgeDivergenceDtos.Report;
import com.agilespace.backend.repository.KnowledgeDocRelationRepository;
import com.agilespace.backend.repository.KnowledgeRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("KnowledgeDivergenceService - código x TDN por identificadores")
class KnowledgeDivergenceServiceTest {

    @Mock
    private KnowledgeRepository knowledgeRepository;
    @Mock
    private KnowledgeDocRelationRepository relationRepository;
    @InjectMocks
    private KnowledgeDivergenceService service;

    private static KnowledgeDocument doc(String source, String ext, String content) {
        return KnowledgeDocument.builder().id(UUID.randomUUID()).source(source).externalId(ext).title(ext)
                .moduleName("pedidos").status("published").content(content).build();
    }

    @Test
    @DisplayName("extrai rotas (parâmetros normalizados), crases, camelCase e snake_case")
    void extractsIdentifiers() {
        Set<String> ids = KnowledgeDivergenceService.identifiers(
                "POST /pedidos/{id}/itens e GET /pedidos/:pedidoId. Use `statusCode` no OrderService.createOrder; "
                        + "tabela tb_pedido_item. Texto comum sem nada.");

        assertTrue(ids.contains("/pedidos/{}/itens"));
        assertTrue(ids.contains("/pedidos/{}"));
        assertTrue(ids.contains("statuscode"));
        assertFalse(ids.contains("orderservice"), "nome de classe não é campo");
        assertTrue(ids.contains("createorder"));
        assertTrue(ids.contains("tb_pedido_item"));
        assertFalse(ids.contains("texto"));
        assertTrue(KnowledgeDivergenceService.identifiers(null).isEmpty());
    }

    @Test
    @DisplayName("limiares de status")
    void statusThresholds() {
        assertEquals("aligned", KnowledgeDivergenceService.status(0.7));
        assertEquals("review", KnowledgeDivergenceService.status(0.69));
        assertEquals("review", KnowledgeDivergenceService.status(0.3));
        assertEquals("diverges", KnowledgeDivergenceService.status(0.29));
    }

    @Test
    @DisplayName("relatório: pior par primeiro, diferenças dos dois lados e código sem TDN listado")
    void reportOrdersAndListsUnlinked() {
        KnowledgeDocument codeA = doc("code", "p:A.md", "/pedidos /pedidos/{id} orderTotal tb_pedido");
        KnowledgeDocument tdnA = doc("tdn", "1", "/pedidos /pedidos/{id} orderTotal tb_pedido");
        KnowledgeDocument codeB = doc("code", "p:B.md", "/clientes /clientes/{id} customerName tb_cliente");
        KnowledgeDocument tdnB = doc("tdn", "2", "/fornecedores supplierName");
        KnowledgeDocument codeC = doc("code", "p:C.md", "/itens");
        KnowledgeDocRelation r1 = KnowledgeDocRelation.builder().documentId(codeA.getId()).relatedDocumentId(tdnA.getId()).build();
        // relação gravada no sentido inverso e duplicada: conta uma vez
        KnowledgeDocRelation r2 = KnowledgeDocRelation.builder().documentId(tdnB.getId()).relatedDocumentId(codeB.getId()).build();
        KnowledgeDocRelation r2dup = KnowledgeDocRelation.builder().documentId(codeB.getId()).relatedDocumentId(tdnB.getId()).build();
        when(relationRepository.findAll()).thenReturn(List.of(r1, r2, r2dup));
        when(knowledgeRepository.findAllById(any())).thenReturn(List.of(codeA, tdnA, codeB, tdnB));
        when(knowledgeRepository.findBySourceAndStatusIn(any(), any())).thenReturn(List.of(codeA, codeB, codeC));

        Report r = service.report(null, null);

        assertEquals(2, r.pairCount());
        assertEquals(1, r.diverging());
        assertEquals(1, r.aligned());
        assertEquals("p:B.md", r.pairs().get(0).code().externalId());
        assertEquals("diverges", r.pairs().get(0).status());
        assertTrue(r.pairs().get(0).onlyInCode().contains("customername"));
        assertTrue(r.pairs().get(0).onlyInTdn().contains("suppliername"));
        assertEquals(1.0, r.pairs().get(1).similarity());
        assertEquals(List.of("p:C.md"), r.unlinkedCode());
        assertEquals(1, r.unlinkedCodeCount());
    }

    @Test
    @DisplayName("filtro por módulo e docs fora de publicado/indexado são ignorados")
    void moduleFilterAndStatus() {
        KnowledgeDocument code = doc("code", "p:A.md", "/a");
        code.setModuleName("outro");
        KnowledgeDocument tdn = doc("tdn", "1", "/a");
        KnowledgeDocument deleted = doc("code", "p:D.md", "/d");
        deleted.setStatus("deleted");
        when(relationRepository.findAll()).thenReturn(List.of(
                KnowledgeDocRelation.builder().documentId(code.getId()).relatedDocumentId(tdn.getId()).build(),
                KnowledgeDocRelation.builder().documentId(deleted.getId()).relatedDocumentId(tdn.getId()).build()));
        when(knowledgeRepository.findAllById(any())).thenReturn(List.of(code, tdn, deleted));
        when(knowledgeRepository.findBySourceAndStatusIn(any(), any())).thenReturn(List.of(code));

        assertEquals(0, service.report("pedidos", null).pairCount());
        assertEquals(1, service.report("outro", null).pairCount());
    }

    @Test
    @DisplayName("ruído de código fica de fora: caminhos de arquivo, Java/SQL em bloco, anotações, classes e constantes")
    void ignoresCodeOnlyNoise() {
        String text = String.join("\n",
                "Arquivo `src/main/java/com/x/ProdutoService.java` e /src/main/resources/application.yml.",
                "```java",
                "@Value(\"${a.b}\") private String codigoInterno; class ProdutoService {}",
                "```",
                "```sql",
                "select coluna_secreta from tb_interna",
                "```",
                "Campos `codigoProduto`, `descricao`, `MAX_ITENS`, `ProdutoDto` e `@Value(\"x\")`.",
                "```json",
                "{ \"precoVenda\": 1 }",
                "```",
                "Rota GET /produto/{id} e tabela pcprodut_item.");

        Set<String> ids = KnowledgeDivergenceService.identifiers(text);

        assertTrue(ids.contains("/produto/{}"));
        assertTrue(ids.contains("codigoproduto"));
        assertTrue(ids.contains("descricao"));
        assertTrue(ids.contains("pcprodut_item"));
        assertTrue(ids.contains("precovenda"), "campo dentro de bloco json é contrato");
        assertFalse(ids.stream().anyMatch(i -> i.contains(".java") || i.contains("/src/") || i.contains("yml")));
        assertFalse(ids.contains("codigointerno"), "variável de bloco Java");
        assertFalse(ids.contains("coluna_secreta"), "SQL em bloco");
        assertFalse(ids.contains("max_itens"), "constante em caixa alta");
        assertFalse(ids.contains("produtodto"));
        assertFalse(ids.contains("produtoservice"));
    }

    @Test
    @DisplayName("sufixos de bean/classe em lowerCamel não contam como campo")
    void beanSuffixIgnored() {
        Set<String> ids = KnowledgeDivergenceService.identifiers("usa pedidoService e pedidoRepository com codigoPedido");

        assertEquals(Set.of("codigopedido"), ids);
    }

    @Test
    @DisplayName("caminho de arquivo não é rota")
    void filePathsAreNotRoutes() {
        assertTrue(KnowledgeDivergenceService.isFilePath("/src/main/java/a/B"));
        assertTrue(KnowledgeDivergenceService.isFilePath("/com/empresa/Foo"));
        assertTrue(KnowledgeDivergenceService.isFilePath("/x/Foo.java"));
        assertFalse(KnowledgeDivergenceService.isFilePath("/produto/atualizar/{}"));
    }

    @Test
    @DisplayName("rota relativa no código e completa no TDN contam como a mesma")
    void relativeAndFullRoutesAreShared() {
        KnowledgeDocument code = doc("code", "p:P.md", "GET /precos-fixos e GET /precos-fixos/{id} e /so-no-codigo");
        KnowledgeDocument tdn = doc("tdn", "9", "GET /winthor/precos/v1/precos-fixos e /winthor/precos/v1/precos-fixos/{id} e /so-no-tdn");

        var pair = service.compare(code, tdn);

        assertEquals(2, pair.shared());
        assertEquals(List.of("/so-no-codigo"), pair.onlyInCode());
        assertEquals(List.of("/so-no-tdn"), pair.onlyInTdn());
    }

    @Test
    @DisplayName("reconcileRoutes: só casa por sufixo de rota, nunca campo comum")
    void reconcileOnlyRoutes() {
        Set<String> onlyCode = new java.util.TreeSet<>(List.of("/aa/bb", "codigoproduto"));
        Set<String> onlyTdn = new java.util.TreeSet<>(List.of("/x/aa/bb", "codigoproduto2"));
        Set<String> shared = new java.util.TreeSet<>();

        KnowledgeDivergenceService.reconcileRoutes(onlyCode, onlyTdn, shared);

        assertEquals(Set.of("/x/aa/bb"), shared);
        assertEquals(Set.of("codigoproduto"), onlyCode);
        assertEquals(Set.of("codigoproduto2"), onlyTdn);
    }

    @Test
    @DisplayName("campos genéricos do envelope e de paginação não entram")
    void envelopeFieldsIgnored() {
        Set<String> ids = KnowledgeDivergenceService.identifiers(
                "`data` `message` `success` hasNext pageId parseLastChange e codigoProduto");

        assertEquals(Set.of("codigoproduto"), ids);
    }

    @Test
    @DisplayName("active, status e lastChange são campos de negócio: entram na similaridade e em sharedItems")
    void activeStatusLastChangeAreBusinessFields() {
        KnowledgeDocument code = doc("code", "p:N.md", "`codigoProduto` `active` `status` lastChange `soNoCodigo`");
        KnowledgeDocument tdn = doc("tdn", "30", "`codigoProduto` `active` `status` lastChange");

        var pair = service.compare(code, tdn);

        assertTrue(pair.sharedItems().containsAll(List.of("active", "status", "lastchange", "codigoproduto")));
        assertEquals(List.of("soNoCodigo".toLowerCase()), pair.onlyInCode());
        assertTrue(pair.informativeOnlyInCode().isEmpty());
        assertTrue(pair.informativeOnlyInTdn().isEmpty());
    }

    @Test
    @DisplayName("pageId (parâmetro da URL do TDN) é descartado: não aparece em lista nenhuma")
    void pageIdDiscarded() {
        KnowledgeDocument code = doc("code", "p:O.md", "`codigoProduto`");
        KnowledgeDocument tdn = doc("tdn", "31", "`codigoProduto` pageId");

        var pair = service.compare(code, tdn);

        assertTrue(pair.informativeOnlyInTdn().isEmpty());
        assertTrue(pair.onlyInTdn().isEmpty());
    }

    @Test
    @DisplayName("colunas de tabela coladas, formatos de data e nomes de método não entram")
    void gluedTokensFormatsAndMethodsIgnored() {
        Set<String> ids = KnowledgeDivergenceService.identifiers(
                "codeptoInteirocodeDepartmentData filialInteiro3freightPercentagePcregiao ddTHH "
                        + "consultarPrecoFixo aBcDeFgHiJk codigoPrecoFixo");

        assertEquals(Set.of("codigoprecofixo"), ids);
    }

    @Test
    @DisplayName("campos legítimos com tipo no nome ou verbo em inglês de campo continuam")
    void legitimateFieldsKept() {
        Set<String> ids = KnowledgeDivergenceService.identifiers("textoLivre decimalPlaces updateDate createdAt");

        assertEquals(Set.of("textolivre", "decimalplaces", "updatedate", "createdat"), ids);
    }

    @Test
    @DisplayName("rota base do código absorve rotas do TDN que a contêm como segmento (consultar, integracao)")
    void baseRouteAbsorbsLongerTdnRoutes() {
        Set<String> onlyCode = new java.util.TreeSet<>(List.of("/regiao"));
        Set<String> onlyTdn = new java.util.TreeSet<>(List.of("/winthor/cliente/v1/regiao",
                "/winthor/cliente/v1/regiao/consultar", "/winthor/integracao/cliente/v1/regiao/consultar", "/outra/rota"));
        Set<String> shared = new java.util.TreeSet<>();

        KnowledgeDivergenceService.reconcileRoutes(onlyCode, onlyTdn, shared);

        assertTrue(onlyCode.isEmpty());
        assertEquals(Set.of("/outra/rota"), onlyTdn);
        assertEquals(1, shared.size());
    }

    @Test
    @DisplayName("rota específica casa primeiro; rota curta ou genérica não absorve nada")
    void specificFirstAndShortRoutesIgnored() {
        Set<String> onlyCode = new java.util.TreeSet<>(List.of("/precos-fixos", "/precos-fixos/{}", "/v1"));
        Set<String> onlyTdn = new java.util.TreeSet<>(List.of("/winthor/precos/v1/precos-fixos",
                "/winthor/precos/v1/precos-fixos/{}", "/x/v1/y"));
        Set<String> shared = new java.util.TreeSet<>();

        KnowledgeDivergenceService.reconcileRoutes(onlyCode, onlyTdn, shared);

        assertEquals(Set.of("/v1"), onlyCode);
        assertEquals(Set.of("/x/v1/y"), onlyTdn);
        assertEquals(2, shared.size());
    }

    @Test
    @DisplayName("literais e /bean não são identificadores")
    void literalsAndBeanRouteIgnored() {
        Set<String> ids = KnowledgeDivergenceService.identifiers("`false` `true` `null` e /bean e /beans e GET /produto/{id}");

        assertEquals(Set.of("/produto/{}"), ids);
    }

    @Test
    @DisplayName("coluna colada com tipo em português no meio é descartada; campo curto com Inteiro continua")
    void gluedPortugueseTypeSubstring() {
        Set<String> ids = KnowledgeDivergenceService.identifiers(
                "codmarcainteirobrandcode e numeroInteiro e codigo_inteiro_marca_unidade_embalagem");

        assertTrue(ids.contains("numerointeiro"));
        assertFalse(ids.contains("codmarcainteirobrandcode"));
        assertFalse(ids.contains("codigo_inteiro_marca_unidade_embalagem"));
    }

    @Test
    @DisplayName("rota com 2+ segmentos dentro de bloco cercado é extraída; rota de um segmento no bloco não")
    void routesInsideFencedBlocks() {
        String text = String.join("\n", "Mapeamento:", "```",
                "| Path completo | `/winthor/integracao/cliente/v1/regiao` |",
                "@RequestMapping(\"/regiao\")", "x = total /count;", "```", "");

        Set<String> ids = KnowledgeDivergenceService.identifiers(text);

        assertTrue(ids.contains("/winthor/integracao/cliente/v1/regiao"));
        assertFalse(ids.contains("/regiao"), "um segmento só dentro de bloco não conta");
        assertFalse(ids.contains("/count"));
    }

    @Test
    @DisplayName("tag de fechamento XML não vira rota")
    void xmlClosingTagsAreNotRoutes() {
        assertTrue(KnowledgeDivergenceService.identifiers("<bean id=x></bean> </property> e GET /produto/{id}")
                .equals(Set.of("/produto/{}")));
    }

    @Test
    @DisplayName("campo + pc + tabela colados saem dos identificadores, mas confirmam o campo do código")
    void gluedTableColumnsConfirmCodeFields() {
        KnowledgeDocument code = doc("code", "p:P.md", "`clientId` `branchActivityId` `selfService` `id` e `codigoUnico`");
        KnowledgeDocument tdn = doc("tdn", "7",
                "clientIdPcprecoprom branchActivityIdPcprecoprom e codigoUnico no TDN");

        var tokens = KnowledgeDivergenceService.analyze(tdn.getContent());
        var pair = service.compare(code, tdn);

        assertTrue(tokens.glued().contains("clientidpcprecoprom"));
        assertFalse(tokens.clean().contains("clientidpcprecoprom"));
        assertTrue(pair.onlyInTdn().isEmpty());
        assertEquals(List.of("selfservice"), pair.onlyInCode());
    }

    @Test
    @DisplayName("tabela do TDN sem separador (tipo(N)campoDescrição): o campo do código é reconhecido")
    void tdnTableCellsRecognizeCodeFields() {
        KnowledgeDocument code = doc("code", "p:PD.md",
                "`clientId` `groupClientId` `barCode` `branchActivityId` `squareId` `soNoCodigo`");
        KnowledgeDocument tdn = doc("tdn", "10",
                "pcdesconto.codclinumber(9)clientIdCódigo do Clientepcdesconto.codgruponumber(10)groupClientIdCódigo do grupo "
                        + "pcdesconto.codauxiliarnumber(20,0)barCodeCódigo auxiliar pcdesconto.codativnumber(6)"
                        + "branchActivityIdCódigo do ramo pcdesconto.codpracanumber(4)squareIdCódigo da praça "
                        + "pcdesconto.novocampovarchar2(10)campoSoNoTdnDescrição");

        var pair = service.compare(code, tdn);

        assertTrue(pair.sharedItems().containsAll(List.of("clientid", "groupclientid", "barcode", "branchactivityid", "squareid")));
        assertEquals(List.of("sonocodigo"), pair.onlyInCode());
        assertEquals(1, pair.onlyInTdn().size(), "o campo que ninguém do código explica continua só no TDN");
        assertTrue(pair.onlyInTdn().get(0).startsWith("camposonotdn"));
    }

    @Test
    @DisplayName("campo de célula seguido de espaço não vira também identificador limpo duplicado")
    void cellFieldNotDuplicatedAsCleanToken() {
        KnowledgeDocument code = doc("code", "p:Q.md", "`endQtd` `startQtd` `useMainProductId`");
        KnowledgeDocument tdn = doc("tdn", "11",
                "pcdesconto.qtdfinalnumber(9)endQtdQuantidade final pcdesconto.qtdinicialnumber(9)startQtdQuantidade inicial "
                        + "pcdesconto.usaprincnumber(1)useMainProductIdAtiva sim");

        var tokens = KnowledgeDivergenceService.analyze(tdn.getContent());
        var pair = service.compare(code, tdn);

        assertTrue(tokens.clean().isEmpty(), "campo+descrição colados não são identificadores comparáveis: " + tokens.clean());
        assertTrue(pair.onlyInTdn().isEmpty());
        assertTrue(pair.onlyInCode().isEmpty());
        assertEquals(3, pair.shared());
    }

    @Test
    @DisplayName("detailedMessage (erro padrão) e pageable não são campos de contrato")
    void errorEnvelopeAndPageableIgnored() {
        assertEquals(Set.of("codigoproduto"), KnowledgeDivergenceService.identifiers(
                "detailedMessage e `pageable` e codigoProduto"));
    }

    @Test
    @DisplayName("envelope só de um lado vai para a lista informativa e não muda a similaridade")
    void envelopeFieldsAreInformativeNotScored() {
        KnowledgeDocument code = doc("code", "p:E.md", "`codigoProduto` `precoVenda` `descricaoItem` hasNext");
        KnowledgeDocument tdnSem = doc("tdn", "20", "`codigoProduto` `precoVenda` `descricaoItem` hasNext");
        KnowledgeDocument tdnCom = doc("tdn", "21",
                "`codigoProduto` `precoVenda` `descricaoItem` hasNext detailedMessage parseLastChange `message`");

        var base = service.compare(code, tdnSem);
        var com = service.compare(code, tdnCom);

        assertEquals(base.similarity(), com.similarity(), "o envelope não entra na similaridade");
        assertEquals(base.shared(), com.shared());
        assertEquals(base.status(), com.status());
        assertEquals(List.of("detailedmessage", "message", "parselastchange"), com.informativeOnlyInTdn());
        assertTrue(com.informativeOnlyInCode().isEmpty());
        assertTrue(base.informativeOnlyInTdn().isEmpty(), "hasNext nos dois lados não é listado");
        assertFalse(com.onlyInTdn().contains("detailedmessage"));
    }

    @Test
    @DisplayName("envelope só no código também é listado, do lado certo")
    void envelopeOnlyInCodeListed() {
        KnowledgeDocument code = doc("code", "p:F.md", "`codigoProduto` parseLastChange `success`");
        KnowledgeDocument tdn = doc("tdn", "22", "`codigoProduto`");

        var pair = service.compare(code, tdn);

        assertEquals(List.of("parselastchange", "success"), pair.informativeOnlyInCode());
        assertTrue(pair.informativeOnlyInTdn().isEmpty());
    }

    @Test
    @DisplayName("descartado de verdade não aparece nem na lista informativa")
    void discardedNeverInformative() {
        KnowledgeDocument code = doc("code", "p:G.md", "`codigoProduto` `boolean` `valueOf` `true`");
        KnowledgeDocument tdn = doc("tdn", "23", "`codigoProduto`");

        var pair = service.compare(code, tdn);

        assertTrue(pair.informativeOnlyInCode().isEmpty());
        assertTrue(pair.onlyInCode().isEmpty());
    }

    @Test
    @DisplayName("tipos Java em crases (boolean, int, dto, enum) não são campos")
    void javaTypesIgnored() {
        assertEquals(Set.of("codigoproduto"), KnowledgeDivergenceService.identifiers(
                "`boolean` `int` `long` `string` `dto` `enum` `void` e `codigoProduto`"));
    }

    @Test
    @DisplayName("métodos da biblioteca Java (valueOf, toString) não são campos")
    void javaLibraryMethodsIgnored() {
        assertEquals(Set.of("codigoproduto"), KnowledgeDivergenceService.identifiers(
                "String.valueOf(x) e `toString` e hashCode e isEmpty e codigoProduto"));
    }

    @Test
    @DisplayName("campo de célula só é lido depois de tipo(N): texto comum com parênteses não conta")
    void cellFieldNeedsTypeWithSize() {
        var tokens = KnowledgeDivergenceService.analyze("veja (9)clientIdCodigo e foo(3)barBaz e number(9) clientId");

        assertTrue(tokens.cell().isEmpty());
        assertTrue(tokens.glued().isEmpty());
    }

    @Test
    @DisplayName("reconcileGlued: campo curto não casa e rota nunca casa")
    void reconcileGluedShortFieldsAndRoutes() {
        Set<String> onlyCode = new java.util.TreeSet<>(List.of("id", "/clientid", "clientid"));
        Set<String> shared = new java.util.TreeSet<>();

        KnowledgeDivergenceService.reconcileGlued(onlyCode, Set.of("clientidpcprecoprom"), shared);

        assertEquals(Set.of("id", "/clientid"), onlyCode);
        assertEquals(Set.of("clientid"), shared);
    }

    @Test
    @DisplayName("sharedItems lista o compartilhado, incluindo rota reconhecida por sufixo e campo dentro de coluna colada")
    void sharedItemsListed() {
        KnowledgeDocument code = doc("code", "p:R.md", "GET /regiao e `clientId` e `codigoUnico` e `soNoCodigo`");
        KnowledgeDocument tdn = doc("tdn", "8",
                "GET /winthor/cliente/v1/regiao e clientIdPcprecoprom e codigoUnico");

        var pair = service.compare(code, tdn);

        assertEquals(pair.shared(), pair.sharedItems().size());
        assertTrue(pair.sharedItems().contains("codigounico"));
        assertTrue(pair.sharedItems().contains("clientid"), "campo reconhecido dentro de token colado");
        assertTrue(pair.sharedItems().contains("/winthor/cliente/v1/regiao"), "rota por sufixo");
        assertEquals(List.of("sonocodigo"), pair.onlyInCode());
    }

    @Test
    @DisplayName("sharedItems respeita o limite de 30 itens e shared mantém a contagem real")
    void sharedItemsCapped() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append("campoNumero").append((char) ('A' + i % 26)).append((char) ('a' + i / 26)).append(' ');
        }
        KnowledgeDocument code = doc("code", "p:G.md", sb.toString());
        KnowledgeDocument tdn = doc("tdn", "9", sb.toString());

        var pair = service.compare(code, tdn);

        assertEquals(40, pair.shared());
        assertEquals(KnowledgeDivergenceService.MAX_LIST, pair.sharedItems().size());
    }
}
