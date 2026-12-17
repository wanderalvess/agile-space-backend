package com.agilespace.backend.massa;

import com.agilespace.backend.controller.MassaApiV1Controller;
import com.agilespace.backend.domain.MassaReceita;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.mcp.McpMassaTools;
import com.agilespace.backend.repository.MassaReceitaRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.ApiKeyAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Receitas de massa de dados da squad")
class MassaReceitaServiceTest {

    static final String SQ = "SQ1";
    static final String DDL = "CREATE TABLE PCCLIENT (CODCLI NUMBER(6) PRIMARY KEY, CLIENTE VARCHAR2(60) NOT NULL);\n"
            + "CREATE TABLE PCPEDC (NUMPED NUMBER(10) PRIMARY KEY, CODCLI NUMBER(6) NOT NULL);";

    MassaReceitaRepository repository;
    SquadAccessService access;
    UserRepository users;
    MassaReceitaService service;
    Map<String, MassaReceita> banco = new HashMap<>();

    @BeforeEach
    void setup() {
        repository = mock(MassaReceitaRepository.class);
        access = mock(SquadAccessService.class);
        users = mock(UserRepository.class);
        service = new MassaReceitaService(repository, new MassaService(), access, users);
        when(access.matchesSquad(eq(SQ), anyString(), any())).thenReturn(true);
        when(access.isSquadLeadership(eq(SQ), eq("lider"), any())).thenReturn(true);
        when(repository.save(any())).thenAnswer(i -> {
            MassaReceita r = i.getArgument(0);
            banco.put(r.getId(), r);
            return r;
        });
        when(repository.findByIdAndSquadId(anyString(), eq(SQ))).thenAnswer(i -> Optional.ofNullable(banco.get((String) i.getArgument(0))));
        when(repository.findBySquadIdOrderByNomeAsc(SQ)).thenAnswer(i -> new ArrayList<>(banco.values()));
        User ana = new User();
        ana.setId("ana");
        ana.setName("Ana Teste");
        when(users.findAllById(any())).thenReturn(List.of(ana));
    }

    static MassaReceitaService.ReceitaRequest req(String nome) {
        return new MassaReceitaService.ReceitaRequest(nome, "Clientes e pedidos", DDL,
                List.of(new MassaGerador.PedidoTabela("PCCLIENT", 5, null), new MassaGerador.PedidoTabela("PCPEDC", 3, null)),
                new MassaGerador.Opcoes("RECONHECIDAS", "WINTHOR", true, 99L));
    }

    @Test
    @DisplayName("Criar guarda DDL e escolhas (sem a semente) e devolve quem criou")
    void criar() {
        MassaReceitaService.Receita r = service.criar(SQ, "ana", "MEMBER", req("Pedidos"));
        assertEquals("Pedidos", r.nome());
        assertEquals("Ana Teste", r.autor());
        assertEquals(2, r.tabelas().size());
        assertEquals("WINTHOR", r.opcoes().esquema());
        assertNull(r.opcoes().semente(), "cada geração sorteia a sua");
        assertTrue(r.podeApagar());
    }

    @Test
    @DisplayName("Fora da squad: 403 em tudo")
    void foraDaSquad() {
        when(access.matchesSquad(eq(SQ), eq("intruso"), any())).thenReturn(false);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.listar(SQ, "intruso", "MEMBER")).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.criar(SQ, "intruso", "MEMBER", req("X"))).getStatusCode());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("Validações: nome, DDL sem tabela, quantidade e nome repetido")
    void validacoes() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.criar(SQ, "ana", "MEMBER",
                new MassaReceitaService.ReceitaRequest(" ", null, DDL, List.of(), null))).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.criar(SQ, "ana", "MEMBER",
                new MassaReceitaService.ReceitaRequest("A", null, "SELECT 1 FROM DUAL", List.of(), null))).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, () -> service.criar(SQ, "ana", "MEMBER",
                new MassaReceitaService.ReceitaRequest("A", null, DDL, List.of(new MassaGerador.PedidoTabela("PCCLIENT", 5000, null)), null))).getStatusCode());
        when(repository.existsBySquadIdAndNomeIgnoreCase(SQ, "Pedidos")).thenReturn(true);
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class, () -> service.criar(SQ, "ana", "MEMBER", req("Pedidos"))).getStatusCode());
    }

    @Test
    @DisplayName("Apagar: autor e liderança podem; outro integrante não")
    void apagar() {
        String id = service.criar(SQ, "ana", "MEMBER", req("Pedidos")).id();
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, () -> service.apagar(SQ, id, "bob", "MEMBER")).getStatusCode());
        assertFalse(service.obter(SQ, id, "bob", "MEMBER").podeApagar());
        service.apagar(SQ, id, "lider", "MEMBER");
        verify(repository).delete(any());
    }

    @Test
    @DisplayName("Receita de outra squad não aparece (404)")
    void outraSquad() {
        String id = service.criar(SQ, "ana", "MEMBER", req("Pedidos")).id();
        when(access.matchesSquad(eq("SQ2"), anyString(), any())).thenReturn(true);
        when(repository.findByIdAndSquadId(id, "SQ2")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class, () -> service.obter("SQ2", id, "ana", "MEMBER")).getStatusCode());
    }

    @Test
    @DisplayName("Gerar da receita: usa as escolhas salvas; quantidade e semente opcionais")
    void gerar() {
        String id = service.criar(SQ, "ana", "MEMBER", req("Pedidos")).id();
        MassaGerador.Resultado r = service.gerar(SQ, id, null, 5L);
        assertEquals(List.of(5, 3), r.ordem().stream().map(MassaGerador.Resumo::linhas).toList());
        assertTrue(r.sql().contains("INSERT INTO WINTHOR.PCCLIENT"));
        assertEquals(r.sql(), service.gerar(SQ, id, null, 5L).sql());
        MassaGerador.Resultado dois = service.gerar(SQ, id, 2, null);
        assertEquals(List.of(2, 2), dois.ordem().stream().map(MassaGerador.Resumo::linhas).toList());
    }

    @Test
    @DisplayName("Atualizar troca nome e escolhas e marca quem mexeu")
    void atualizar() {
        String id = service.criar(SQ, "ana", "MEMBER", req("Pedidos")).id();
        service.atualizar(SQ, id, "bob", "MEMBER", req("Pedidos v2"));
        ArgumentCaptor<MassaReceita> cap = ArgumentCaptor.forClass(MassaReceita.class);
        verify(repository, times(2)).save(cap.capture());
        assertEquals("Pedidos v2", cap.getValue().getNome());
        assertEquals("bob", cap.getValue().getAtualizadoPor());
        assertEquals("ana", cap.getValue().getCriadoPor());
        assertNotNull(cap.getValue().getAtualizadoEm());
        assertTrue(cap.getValue().getAtualizadoEm().isAfter(LocalDateTime.of(2026, 1, 1, 0, 0)));
    }

    // ------------------------------------------------------------------ API v1

    HttpServletRequest chave(String squadDaChave, Set<String> escopos) {
        HttpServletRequest r = mock(HttpServletRequest.class);
        when(r.getAttribute(ApiKeyAuthenticationFilter.ATTR_API_KEY_SQUAD_ID)).thenReturn(squadDaChave);
        when(r.getAttribute(ApiKeyAuthenticationFilter.ATTR_API_KEY_SCOPES)).thenReturn(escopos);
        when(r.getAttribute(ApiKeyAuthenticationFilter.ATTR_API_KEY_GRANDFATHERED)).thenReturn(false);
        return r;
    }

    @Test
    @DisplayName("API v1: exige SQUAD_READ e barra chave de outra squad")
    void apiV1() {
        String id = service.criar(SQ, "ana", "MEMBER", req("Pedidos")).id();
        MassaApiV1Controller api = new MassaApiV1Controller(new MassaService(), service);
        assertEquals(1, api.receitas(SQ, chave(SQ, Set.of("SQUAD_READ"))).size());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> api.receitas(SQ, chave("SQ2", Set.of("SQUAD_READ")))).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> api.receitas(SQ, chave(SQ, Set.of("KNOWLEDGE_READ")))).getStatusCode());
        assertEquals(3, api.gerarReceita(SQ, id, new MassaApiV1Controller.GerarReceitaRequest(3, 1L), chave(null, Set.of("SQUAD_READ")))
                .ordem().get(0).linhas(), "chave sem squad (admin) não tem restrição");
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> api.gerar(new MassaService.Pedido("", null, null), chave(SQ, Set.of("SQUAD_READ")))).getStatusCode());
    }

    @Test
    @DisplayName("MCP: \"PCCLIENT=10, PCPEDC=5\" vira pedidos; número inválido explica o formato")
    void mcpTabelas() {
        var t = McpMassaToolsAcesso.tabelas("pcclient=10, PCPEDC: 5\nPCPEDI");
        assertEquals(List.of("PCCLIENT", "PCPEDC", "PCPEDI"), t.stream().map(MassaGerador.PedidoTabela::nome).toList());
        assertEquals(List.of(10, 5, 10), t.stream().map(MassaGerador.PedidoTabela::quantidade).toList());
        assertTrue(McpMassaToolsAcesso.tabelas(" ").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> McpMassaToolsAcesso.tabelas("PCCLIENT=dez"));
    }

    /** Acesso ao método de pacote do McpMassaTools (outro pacote). */
    static final class McpMassaToolsAcesso {
        static List<MassaGerador.PedidoTabela> tabelas(String s) {
            try {
                var m = McpMassaTools.class.getDeclaredMethod("tabelas", String.class);
                m.setAccessible(true);
                @SuppressWarnings("unchecked")
                List<MassaGerador.PedidoTabela> out = (List<MassaGerador.PedidoTabela>) m.invoke(null, s);
                return out;
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw new IllegalStateException(e);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
