package com.agilespace.backend.service;

import com.agilespace.backend.dto.JoltTransformRequestDto;
import com.agilespace.backend.dto.JoltTransformResponseDto;
import com.bazaarvoice.jolt.Chainr;
import com.bazaarvoice.jolt.exception.JoltException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class JoltJavaEngineService {

    /** Limites de entrada: o endpoint exige login, mas qualquer pessoa logada pode mandar payload grande: precisa ser barato de recusar. */
    static final int MAX_INPUT_NODES = 200_000;
    static final int MAX_SPEC_NODES = 20_000;
    static final int MAX_DEPTH = 64;
    static final long MAX_TEXT_CHARS = 2_000_000L;
    static final int MAX_SPEC_OPERATIONS = 50;
    static final long TIMEOUT_MS = 10_000L;
    private static final int MAX_ERROR_CHARS = 400;

    private final ObjectMapper objectMapper;

    /**
     * Pool limitado: o Jolt não é interrompível, então uma transformação travada ocupa uma thread.
     * Com fila curta, o excesso é recusado com "servidor ocupado" em vez de acumular trabalho.
     */
    private final ExecutorService executor = new ThreadPoolExecutor(
            2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
            r -> {
                Thread t = new Thread(r, "jolt-transform");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy());

    /** Erro de entrada do usuário (mensagem segura para devolver ao cliente). */
    static class JoltInputException extends RuntimeException {
        JoltInputException(String message) {
            super(message);
        }
    }

    /**
     * Executa a transformação JOLT utilizando a biblioteca oficial da Bazaarvoice.
     * Entrada e spec têm limite de tamanho/profundidade, a execução tem tempo máximo e
     * falhas inesperadas voltam como mensagem genérica (detalhe só no log).
     */
    public JoltTransformResponseDto transform(JoltTransformRequestDto request) {
        long startTime = System.currentTimeMillis();
        try {
            Future<Object> future;
            try {
                future = executor.submit(() -> run(request));
            } catch (RejectedExecutionException busy) {
                return failure("O servidor está ocupado com outras transformações. Tente novamente em instantes.", startTime);
            }
            Object result;
            try {
                result = future.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                future.cancel(true);
                log.warn("Transformação JOLT excedeu {} ms e foi abandonada", TIMEOUT_MS);
                return failure("A transformação excedeu o tempo máximo de " + (TIMEOUT_MS / 1000)
                        + " segundos. Simplifique a especificação ou reduza o payload.", startTime);
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause();
                if (cause instanceof Exception ex) throw ex;
                throw ee;
            }

            long duration = System.currentTimeMillis() - startTime;
            log.info("Transformação JOLT (Bazaarvoice) executada com sucesso em {} ms", duration);

            return JoltTransformResponseDto.builder()
                    .success(true)
                    .output(result)
                    .executionTimeMs(duration)
                    .engine("JAVA_BAZAARVOICE")
                    .build();

        } catch (JoltInputException | IllegalArgumentException e) {
            log.info("Transformação JOLT recusada: {}", e.getMessage());
            return failure(safeMessage(e.getMessage()), startTime);
        } catch (JsonProcessingException e) {
            return failure("JSON inválido: " + safeMessage(e.getOriginalMessage()), startTime);
        } catch (JoltException e) {
            // Erros do Jolt descrevem a especificação do próprio usuário; seguros de devolver.
            log.info("Erro de especificação JOLT: {}", e.getMessage());
            return failure(safeMessage(e.getMessage()), startTime);
        } catch (Exception e) {
            // Falha inesperada: detalhe só no log; o cliente recebe mensagem genérica.
            log.error("Erro inesperado na transformação JOLT", e);
            return failure("Falha ao executar a transformação. Verifique a entrada e a especificação.", startTime);
        }
    }

    private Object run(JoltTransformRequestDto request) throws Exception {
        Object normalizedInput = normalizeInput(request.getInput());
        List<Object> normalizedSpec = normalizeSpec(request.getSpec());

        if (normalizedSpec == null || normalizedSpec.isEmpty()) {
            throw new IllegalArgumentException("A especificação JOLT (spec) não pode ser vazia e deve ser um array válido.");
        }
        if (normalizedSpec.size() > MAX_SPEC_OPERATIONS) {
            throw new JoltInputException("A especificação tem operações demais (máximo " + MAX_SPEC_OPERATIONS + ").");
        }
        checkSize(normalizedInput, MAX_INPUT_NODES, "O payload de entrada");
        checkSize(normalizedSpec, MAX_SPEC_NODES, "A especificação");

        List<Map<String, Object>> operations = readOperations(normalizedSpec);

        // As operações rodam na ordem em que foram escritas. O Chainr não conhece as da TOTVS, então cada uma delas
        // fecha o trecho anterior, decodifica o resultado até ali e abre o próximo.
        Object current = normalizedInput;
        List<Object> pending = new ArrayList<>();
        for (Map<String, Object> op : operations) {
            if (TOTVS_OPS.contains((String) op.get("operation"))) {
                current = runNative(pending, current);
                pending.clear();
                current = decodeBase64(current, op.get("spec"), 0);
                checkSize(current, MAX_INPUT_NODES, "O payload de entrada");
            } else {
                pending.add(op);
            }
        }
        return runNative(pending, current);
    }

    private static Object runNative(List<Object> operations, Object input) {
        return operations.isEmpty() ? input : Chainr.fromSpec(new ArrayList<>(operations)).transform(input);
    }

    private JoltTransformResponseDto failure(String message, long startTime) {
        return JoltTransformResponseDto.builder()
                .success(false)
                .output(null)
                .error(message)
                .executionTimeMs(System.currentTimeMillis() - startTime)
                .engine("JAVA_BAZAARVOICE")
                .build();
    }

    /** Uma linha, sem trecho de código-fonte do Jackson, com tamanho limitado. */
    static String safeMessage(String raw) {
        if (raw == null || raw.isBlank()) return "Entrada inválida.";
        String msg = raw;
        int nl = msg.indexOf('\n');
        if (nl >= 0) msg = msg.substring(0, nl);
        msg = msg.trim();
        return msg.length() > MAX_ERROR_CHARS ? msg.substring(0, MAX_ERROR_CHARS) + "…" : msg;
    }

    /** Percorre a árvore sem recursão: limita profundidade, quantidade de nós e total de texto. */
    static void checkSize(Object root, int maxNodes, String label) {
        Deque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{root, 1});
        int nodes = 0;
        long chars = 0;
        while (!stack.isEmpty()) {
            Object[] item = stack.pop();
            Object node = item[0];
            int depth = (Integer) item[1];
            if (++nodes > maxNodes) {
                throw new JoltInputException(label + " é grande demais (máximo de " + maxNodes + " elementos).");
            }
            if (depth > MAX_DEPTH) {
                throw new JoltInputException(label + " tem aninhamento profundo demais (máximo " + MAX_DEPTH + " níveis).");
            }
            if (node instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    chars += String.valueOf(e.getKey()).length();
                    stack.push(new Object[]{e.getValue(), depth + 1});
                }
            } else if (node instanceof Collection<?> c) {
                for (Object o : c) stack.push(new Object[]{o, depth + 1});
            } else if (node instanceof CharSequence cs) {
                chars += cs.length();
            }
            if (chars > MAX_TEXT_CHARS) {
                throw new JoltInputException(label + " excede o limite de texto (" + (MAX_TEXT_CHARS / 1_000_000) + " MB).");
            }
        }
    }

    private Object normalizeInput(Object rawInput) throws Exception {
        if (rawInput == null) return Collections.emptyMap();
        if (rawInput instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.isEmpty()) return Collections.emptyMap();
            if (trimmed.length() > MAX_TEXT_CHARS) {
                throw new JoltInputException("O payload de entrada excede o limite de " + (MAX_TEXT_CHARS / 1_000_000) + " MB.");
            }
            return objectMapper.readValue(trimmed, Object.class);
        }
        return rawInput;
    }

    @SuppressWarnings("unchecked")
    private List<Object> normalizeSpec(Object rawSpec) throws Exception {
        if (rawSpec == null) return Collections.emptyList();

        Object parsed = rawSpec;
        if (rawSpec instanceof String str) {
            String trimmed = str.trim();
            if (trimmed.isEmpty()) return Collections.emptyList();
            if (trimmed.length() > MAX_TEXT_CHARS) {
                throw new JoltInputException("A especificação excede o limite de " + (MAX_TEXT_CHARS / 1_000_000) + " MB.");
            }
            parsed = objectMapper.readValue(trimmed, Object.class);
        }

        // Se for um envelope completo de layout TOTVS SmartHub
        if (parsed instanceof Map<?, ?> map) {
            Object candidate = null;
            if (map.containsKey("tabela")) {
                Object tabelaObj = map.get("tabela");
                if (tabelaObj instanceof Map<?, ?> tabelaMap && tabelaMap.get("campos") instanceof List<?> campos) {
                    candidate = extractLayoutTransformacao(campos);
                }
            } else if (map.containsKey("campos") && map.get("campos") instanceof List<?> campos) {
                candidate = extractLayoutTransformacao(campos);
            } else if (map.containsKey("LAYOUTTRANSFORMACAO")) {
                candidate = map.get("LAYOUTTRANSFORMACAO");
            }

            if (candidate != null) {
                if (candidate instanceof String candidateStr) {
                    if (candidateStr.length() > MAX_TEXT_CHARS) {
                        throw new JoltInputException("A especificação excede o limite de " + (MAX_TEXT_CHARS / 1_000_000) + " MB.");
                    }
                    try {
                        parsed = objectMapper.readValue(candidateStr, Object.class);
                    } catch (Exception ignored) {
                        parsed = candidate;
                    }
                } else {
                    parsed = candidate;
                }
            }
        }

        if (parsed instanceof List<?> list) {
            return (List<Object>) list;
        }

        return Collections.emptyList();
    }

    private Object extractLayoutTransformacao(List<?> campos) {
        for (Object campo : campos) {
            if (campo instanceof Map<?, ?> campoMap) {
                Object nome = campoMap.get("nome");
                if ("LAYOUTTRANSFORMACAO".equalsIgnoreCase(String.valueOf(nome))) {
                    return campoMap.get("valor");
                }
            }
        }
        return null;
    }

    /** Operações nativas do Jolt 0.1.8 que a Sandbox executa. */
    public static final List<String> NATIVE_OPS = List.of("shift", "default", "remove", "sort", "cardinality",
            "modify-overwrite-beta", "modify-default-beta", "modify-define-beta");
    /** Operações do Smart Hub da TOTVS, executadas aqui. */
    public static final List<String> TOTVS_OPS = List.of("custom-decode", "custom-totvs");

    /**
     * Confere cada operação. Nome desconhecido é erro com a posição: antes a operação era pulada em silêncio e a saída
     * saía errada como se estivesse certa. A lista fechada também impede que um nome de classe Java chegue ao Chainr,
     * que a carregaria.
     */
    private static List<Map<String, Object>> readOperations(List<Object> spec) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < spec.size(); i++) {
            String where = "Operação " + (i + 1) + " da spec";
            if (!(spec.get(i) instanceof Map<?, ?> item)) {
                throw new JoltInputException(where + ": deve ser um objeto com \"operation\" e \"spec\".");
            }
            Object name = item.get("operation");
            if (name == null || String.valueOf(name).isBlank()) {
                throw new JoltInputException(where + ": falta o campo \"operation\".");
            }
            String op = String.valueOf(name).trim().toLowerCase(Locale.ROOT);
            if (!NATIVE_OPS.contains(op) && !TOTVS_OPS.contains(op)) {
                throw new JoltInputException(where + ": \"" + name + "\" não existe. Use uma destas: "
                        + String.join(", ", NATIVE_OPS) + ", " + String.join(", ", TOTVS_OPS) + ".");
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            item.forEach((k, v) -> copy.put(String.valueOf(k), v));
            copy.put("operation", op);
            out.add(copy);
        }
        return out;
    }

    /**
     * Operação TOTVS {@code custom-decode}/{@code custom-totvs}: decodifica campos Base64 (JSON vira objeto, texto fica
     * texto), já que o Chainr não conhece a operação. A regra segue o mesmo formato das outras specs: chaves com o
     * nome do campo, {@code "*"} (ou {@code "[*]"}) para cada item de lista ou valor de objeto, e na folha uma ação que
     * começa com {@code =base64ToObject}. O motor JS do navegador (jolt-lite) foi removido: a Sandbox executa só aqui.
     */
    @SuppressWarnings("unchecked")
    private Object decodeBase64(Object data, Object rule, int depth) {
        if (data == null || !(rule instanceof Map<?, ?> rules) || depth > MAX_DEPTH) return data;
        if (data instanceof List<?> list) {
            // Uma regra com nome de campo aplicada a uma lista não casa com nada; só "*" desce nela.
            List<Object> out = new ArrayList<>(list);
            Object each = rules.containsKey("*") ? rules.get("*") : rules.get("[*]");
            if (each != null) {
                for (int i = 0; i < out.size(); i++) out.set(i, decodeBase64(out.get(i), each, depth + 1));
            }
            return out;
        }
        if (!(data instanceof Map<?, ?> map)) return data;
        Map<String, Object> out = new LinkedHashMap<>((Map<String, Object>) map);
        for (Map.Entry<?, ?> entry : rules.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object action = entry.getValue();
            if ("*".equals(key) || "[*]".equals(key)) {
                for (Map.Entry<String, Object> field : out.entrySet()) {
                    field.setValue(decodeBase64(field.getValue(), action, depth + 1));
                }
            } else if (action instanceof String fn && fn.startsWith("=base64ToObject")) {
                if (out.get(key) instanceof String encoded) out.put(key, decodeOne(encoded));
            } else if (action instanceof Map<?, ?>) {
                if (out.containsKey(key)) out.put(key, decodeBase64(out.get(key), action, depth + 1));
            }
        }
        return out;
    }

    private Object decodeOne(String encoded) {
        String trimmed = encoded.replaceAll("\\s+", "");
        if (trimmed.isEmpty()) return encoded;
        try {
            // Decodificador estrito: o de MIME ignora o que não é Base64 e transformava texto comum em lixo.
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(Base64.getDecoder().decode(trimmed))).toString();
            try {
                return objectMapper.readValue(decoded, Object.class);
            } catch (Exception notJson) {
                return decoded;
            }
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException notBase64Text) {
            return encoded;
        }
    }
}
