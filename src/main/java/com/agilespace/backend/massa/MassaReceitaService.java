package com.agilespace.backend.massa;

import com.agilespace.backend.domain.MassaReceita;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.MassaReceitaRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.service.SquadAccessService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Receitas de massa de dados da squad: o DDL e as escolhas de cada coluna, para gerar de novo pela tela, pela API v1 ou
 * pelo MCP. Qualquer integrante da squad lê, cria e altera; apagar é de quem criou, da liderança ou de admin.
 */
@Service
@RequiredArgsConstructor
public class MassaReceitaService {

    static final int MAX_RECEITAS = 200;
    static final int MAX_NOME = 120;
    static final int MAX_DESCRICAO = 500;
    static final ZoneId ZONA = ZoneId.of("America/Sao_Paulo");

    private final MassaReceitaRepository repository;
    private final MassaService massaService;
    private final SquadAccessService accessService;
    private final UserRepository userRepository;
    private final ObjectMapper json = new ObjectMapper();

    public record Config(List<MassaGerador.PedidoTabela> tabelas, MassaGerador.Opcoes opcoes) {}

    public record ReceitaRequest(String nome, String descricao, String ddl, List<MassaGerador.PedidoTabela> tabelas,
                                 MassaGerador.Opcoes opcoes) {}

    public record Resumo(String id, String nome, String descricao, List<String> tabelas, String autor, String atualizadoEm,
                         boolean podeApagar) {}

    public record Receita(String id, String nome, String descricao, String ddl, List<MassaGerador.PedidoTabela> tabelas,
                          MassaGerador.Opcoes opcoes, String autor, String atualizadoEm, boolean podeApagar) {}

    // ------------------------------------------------------------------ pela tela (sessão)

    @Transactional(readOnly = true)
    public List<Resumo> listar(String squadId, String userId, String role) {
        exigirMembro(squadId, userId, role);
        return listarDaSquad(squadId, userId, role);
    }

    @Transactional(readOnly = true)
    public Receita obter(String squadId, String id, String userId, String role) {
        exigirMembro(squadId, userId, role);
        return toReceita(buscar(squadId, id), userId, role);
    }

    @Transactional
    public Receita criar(String squadId, String userId, String role, ReceitaRequest req) {
        exigirMembro(squadId, userId, role);
        Validado v = validar(req);
        if (repository.countBySquadId(squadId) >= MAX_RECEITAS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A squad já tem " + MAX_RECEITAS + " receitas. Apague as que não usa mais.");
        }
        if (repository.existsBySquadIdAndNomeIgnoreCase(squadId, v.nome)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma receita com o nome \"" + v.nome + "\" nesta squad.");
        }
        LocalDateTime agora = LocalDateTime.now(ZONA);
        MassaReceita r = MassaReceita.builder().id(UUID.randomUUID().toString()).squadId(squadId).nome(v.nome).descricao(v.descricao)
                .ddl(req.ddl()).config(v.config).criadoPor(userId).criadoEm(agora).atualizadoPor(userId).atualizadoEm(agora).build();
        repository.save(r);
        return toReceita(r, userId, role);
    }

    @Transactional
    public Receita atualizar(String squadId, String id, String userId, String role, ReceitaRequest req) {
        exigirMembro(squadId, userId, role);
        MassaReceita r = buscar(squadId, id);
        Validado v = validar(req);
        if (!r.getNome().equalsIgnoreCase(v.nome) && repository.existsBySquadIdAndNomeIgnoreCase(squadId, v.nome)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma receita com o nome \"" + v.nome + "\" nesta squad.");
        }
        r.setNome(v.nome);
        r.setDescricao(v.descricao);
        r.setDdl(req.ddl());
        r.setConfig(v.config);
        r.setAtualizadoPor(userId);
        r.setAtualizadoEm(LocalDateTime.now(ZONA));
        repository.save(r);
        return toReceita(r, userId, role);
    }

    @Transactional
    public void apagar(String squadId, String id, String userId, String role) {
        exigirMembro(squadId, userId, role);
        MassaReceita r = buscar(squadId, id);
        if (!podeApagar(r, userId, role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só quem criou a receita ou a liderança da squad apaga.");
        }
        repository.delete(r);
    }

    // ------------------------------------------------------------------ pela API v1 e MCP (a chave já foi conferida)

    @Transactional(readOnly = true)
    public List<Resumo> listarDaSquad(String squadId) {
        return listarDaSquad(squadId, null, null);
    }

    /**
     * Gera a massa de uma receita. {@code quantidade} (opcional) troca a quantidade de todas as tabelas; {@code semente}
     * (opcional) repete um lote anterior.
     */
    @Transactional(readOnly = true)
    public MassaGerador.Resultado gerar(String squadId, String id, Integer quantidade, Long semente) {
        MassaReceita r = buscar(squadId, id);
        Config c = ler(r.getConfig());
        List<MassaGerador.PedidoTabela> tabelas = c.tabelas() == null ? List.of() : c.tabelas();
        if (quantidade != null) {
            tabelas = tabelas.stream().map(t -> new MassaGerador.PedidoTabela(t.nome(), quantidade, t.regras())).toList();
        }
        MassaGerador.Opcoes o = c.opcoes() == null ? new MassaGerador.Opcoes(null, null, null, semente)
                : new MassaGerador.Opcoes(c.opcoes().colunas(), c.opcoes().esquema(), c.opcoes().maiusculas(),
                semente != null ? semente : c.opcoes().semente());
        return massaService.gerar(new MassaService.Pedido(r.getDdl(), tabelas, o));
    }

    // ------------------------------------------------------------------ apoio

    private List<Resumo> listarDaSquad(String squadId, String userId, String role) {
        List<MassaReceita> rows = repository.findBySquadIdOrderByNomeAsc(squadId);
        Map<String, String> nomes = nomes(rows.stream().map(MassaReceita::getCriadoPor).toList());
        List<Resumo> out = new ArrayList<>();
        for (MassaReceita r : rows) {
            Config c = ler(r.getConfig());
            List<String> tabelas = c.tabelas() == null ? List.of() : c.tabelas().stream().map(MassaGerador.PedidoTabela::nome).toList();
            out.add(new Resumo(r.getId(), r.getNome(), r.getDescricao(), tabelas, nomes.get(r.getCriadoPor()),
                    r.getAtualizadoEm().toString(), userId != null && podeApagar(r, userId, role)));
        }
        return out;
    }

    private record Validado(String nome, String descricao, String config) {}

    private Validado validar(ReceitaRequest req) {
        if (req == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Envie o nome, o DDL e as tabelas da receita.");
        String nome = req.nome() == null ? "" : req.nome().trim();
        if (nome.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dê um nome à receita.");
        if (nome.length() > MAX_NOME) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nome com até " + MAX_NOME + " caracteres.");
        String desc = req.descricao() == null || req.descricao().isBlank() ? null : req.descricao().trim();
        if (desc != null && desc.length() > MAX_DESCRICAO) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Descrição com até " + MAX_DESCRICAO + " caracteres.");
        }
        List<MassaGerador.PedidoTabela> tabelas = req.tabelas() == null ? List.of() : req.tabelas();
        try {
            MassaGerador.Analise a = massaService.analisar(req.ddl(), req.opcoes());
            if (a.tabelas().isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "O DDL não tem nenhuma tabela reconhecida.");
            // Valida as quantidades e opções do mesmo jeito que a geração.
            if (!tabelas.isEmpty()) massaService.gerar(new MassaService.Pedido(req.ddl(), tabelas.stream()
                    .map(t -> new MassaGerador.PedidoTabela(t.nome(), Math.min(1, t.quantidade() == null ? 1 : t.quantidade()), t.regras()))
                    .toList(), req.opcoes()));
            for (MassaGerador.PedidoTabela t : tabelas) {
                if (t.quantidade() != null && (t.quantidade() < 0 || t.quantidade() > MassaService.MAX_LINHAS)) {
                    throw new IllegalArgumentException("Quantidade de " + t.nome() + " fora do limite: de 0 a " + MassaService.MAX_LINHAS + ".");
                }
            }
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        // A semente não vai para a receita: cada geração sorteia a sua, a não ser que peçam uma.
        MassaGerador.Opcoes o = req.opcoes() == null ? null
                : new MassaGerador.Opcoes(req.opcoes().colunas(), req.opcoes().esquema(), req.opcoes().maiusculas(), null);
        try {
            return new Validado(nome, desc, json.writeValueAsString(new Config(tabelas, o)));
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Não foi possível guardar as escolhas da receita.");
        }
    }

    private Config ler(String config) {
        try {
            return json.readValue(config, Config.class);
        } catch (JsonProcessingException e) {
            return new Config(List.of(), null);
        }
    }

    private MassaReceita buscar(String squadId, String id) {
        return repository.findByIdAndSquadId(id, squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Receita não encontrada nesta squad."));
    }

    private void exigirMembro(String squadId, String userId, String role) {
        if (userId == null || !accessService.matchesSquad(squadId, userId, role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "As receitas são da squad: você não faz parte dela.");
        }
    }

    private boolean podeApagar(MassaReceita r, String userId, String role) {
        return userId.equals(r.getCriadoPor()) || "ADMIN".equalsIgnoreCase(role)
                || accessService.isSquadLeadership(r.getSquadId(), userId, role);
    }

    private Receita toReceita(MassaReceita r, String userId, String role) {
        Config c = ler(r.getConfig());
        String autor = nomes(List.of(r.getCriadoPor() == null ? "" : r.getCriadoPor())).get(r.getCriadoPor());
        return new Receita(r.getId(), r.getNome(), r.getDescricao(), r.getDdl(), c.tabelas() == null ? List.of() : c.tabelas(),
                c.opcoes(), autor, r.getAtualizadoEm().toString(), userId != null && podeApagar(r, userId, role));
    }

    private Map<String, String> nomes(Collection<String> ids) {
        Map<String, String> out = new HashMap<>();
        Set<String> validos = new HashSet<>();
        for (String id : ids) if (id != null && !id.isBlank()) validos.add(id);
        if (validos.isEmpty()) return out;
        for (User u : userRepository.findAllById(validos)) {
            out.put(u.getId(), u.getName() != null && !u.getName().isBlank() ? u.getName() : u.getEmail());
        }
        return out;
    }
}
