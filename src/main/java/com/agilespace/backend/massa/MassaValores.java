package com.agilespace.backend.massa;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Random;

/**
 * Valores falsos e plausíveis para massa de teste. Documentos (CPF, CNPJ) saem com dígitos verificadores válidos, mas
 * ninguém real: nomes e endereços são combinações de listas fixas. Uma {@link Linha} mantém a mesma "pessoa" e o
 * mesmo "lugar" para todas as colunas de um registro (nome combina com e-mail, cidade com UF e CEP).
 */
public final class MassaValores {

    private MassaValores() {}

    static final String[] NOMES = {"Ana", "Bruno", "Carla", "Diego", "Elisa", "Fabio", "Gabriela", "Hugo", "Isabela", "Joao",
            "Karina", "Lucas", "Marina", "Nicolas", "Olivia", "Pedro", "Rafaela", "Samuel", "Tatiana", "Vitor", "Yasmin", "Caio",
            "Leticia", "Mateus", "Renata", "Thiago", "Bianca", "Eduardo", "Fernanda", "Gustavo"};
    static final String[] SOBRENOMES = {"Silva", "Souza", "Oliveira", "Santos", "Pereira", "Lima", "Carvalho", "Ferreira",
            "Rodrigues", "Almeida", "Costa", "Gomes", "Martins", "Araujo", "Ribeiro", "Barbosa", "Rocha", "Dias", "Moreira", "Teixeira"};
    static final String[] RAMOS = {"Distribuidora", "Comercio de Alimentos", "Atacadista", "Supermercado", "Mercearia",
            "Comercial", "Logistica", "Industria de Bebidas", "Armazem", "Emporio"};
    static final String[] PRODUTOS = {"Arroz Tipo 1", "Feijao Carioca", "Acucar Refinado", "Cafe Torrado", "Oleo de Soja",
            "Macarrao Espaguete", "Farinha de Trigo", "Leite Integral", "Biscoito Recheado", "Sabao em Po", "Detergente Liquido",
            "Refrigerante Cola", "Agua Mineral", "Suco de Laranja", "Molho de Tomate", "Sal Refinado", "Achocolatado", "Papel Higienico"};
    static final String[] EMBALAGENS = {"1kg", "5kg", "500g", "900ml", "2L", "1L", "12x1L", "6x2L", "200g", "400g"};
    static final String[] MARCAS = {"Teste", "Exemplo", "Modelo", "Padrao", "Demo"};
    static final String[] RUAS = {"Rua das Flores", "Avenida Brasil", "Rua Sete de Setembro", "Rua XV de Novembro",
            "Avenida Paulista", "Rua da Paz", "Rua Sao Joao", "Avenida Getulio Vargas", "Rua Tiradentes", "Rua do Comercio"};
    static final String[] BAIRROS = {"Centro", "Jardim America", "Vila Nova", "Boa Vista", "Santa Cruz", "Industrial",
            "Sao Jose", "Bela Vista", "Parque das Arvores", "Jardim Europa"};
    /** cidade, UF, prefixo de CEP (5 dígitos) e DDD. */
    static final String[][] LUGARES = {
            {"Sao Paulo", "SP", "01310", "11"}, {"Campinas", "SP", "13015", "19"}, {"Rio de Janeiro", "RJ", "20040", "21"},
            {"Belo Horizonte", "MG", "30130", "31"}, {"Curitiba", "PR", "80010", "41"}, {"Porto Alegre", "RS", "90010", "51"},
            {"Salvador", "BA", "40020", "71"}, {"Recife", "PE", "50030", "81"}, {"Fortaleza", "CE", "60060", "85"},
            {"Goiania", "GO", "74003", "62"}, {"Belem", "PA", "66010", "91"}, {"Manaus", "AM", "69005", "92"},
            {"Florianopolis", "SC", "88010", "48"}, {"Vitoria", "ES", "29010", "27"}, {"Cuiaba", "MT", "78005", "65"}};

    /** Uma "pessoa" e um "lugar" para um registro inteiro. */
    public static final class Linha {
        final Random r;
        final String nome, sobrenome, ramo;
        final String[] lugar;
        final int rua, bairro, numero;

        Linha(Random r) {
            this.r = r;
            nome = NOMES[r.nextInt(NOMES.length)];
            sobrenome = SOBRENOMES[r.nextInt(SOBRENOMES.length)] + " " + SOBRENOMES[r.nextInt(SOBRENOMES.length)];
            ramo = RAMOS[r.nextInt(RAMOS.length)];
            lugar = LUGARES[r.nextInt(LUGARES.length)];
            rua = r.nextInt(RUAS.length);
            bairro = r.nextInt(BAIRROS.length);
            numero = 1 + r.nextInt(3000);
        }

        public String nomePessoa() { return nome + " " + sobrenome; }
        public String razaoSocial() { return sobrenome.split(" ")[0] + " " + ramo + " Ltda"; }
        public String fantasia() { return ramo + " " + sobrenome.split(" ")[0]; }
        public String email() { return sem(nome + "." + sobrenome.split(" ")[0]).toLowerCase(Locale.ROOT) + numero % 100 + "@exemplo.com.br"; }
        public String endereco() { return RUAS[rua]; }
        public String numeroEnd() { return String.valueOf(numero); }
        public String bairro() { return BAIRROS[bairro]; }
        public String cidade() { return lugar[0]; }
        public String uf() { return lugar[1]; }
        public String cep(boolean mascara) {
            String s = lugar[2] + String.format("%03d", numero % 1000);
            return mascara ? s.substring(0, 5) + "-" + s.substring(5) : s;
        }
        public String telefone(boolean mascara) {
            String n = "9" + (1000 + r.nextInt(9000)) + (1000 + r.nextInt(9000));
            return mascara ? "(" + lugar[3] + ") " + n.substring(0, 5) + "-" + n.substring(5) : lugar[3] + n;
        }
    }

    public static Linha linha(Random r) {
        return new Linha(r);
    }

    public static String produto(Random r) {
        return PRODUTOS[r.nextInt(PRODUTOS.length)] + " " + MARCAS[r.nextInt(MARCAS.length)] + " " + EMBALAGENS[r.nextInt(EMBALAGENS.length)];
    }

    // ------------------------------------------------------------------ documentos

    public static String cpf(Random r, boolean mascara) {
        int[] d = new int[11];
        do {
            for (int i = 0; i < 9; i++) d[i] = r.nextInt(10);
        } while (todosIguais(d, 9));
        d[9] = dvCpf(d, 9);
        d[10] = dvCpf(d, 10);
        String s = digitos(d);
        return mascara ? s.substring(0, 3) + "." + s.substring(3, 6) + "." + s.substring(6, 9) + "-" + s.substring(9) : s;
    }

    public static String cnpj(Random r, boolean mascara) {
        int[] d = new int[14];
        do {
            for (int i = 0; i < 8; i++) d[i] = r.nextInt(10);
        } while (todosIguais(d, 8));
        d[8] = 0; d[9] = 0; d[10] = 0; d[11] = 1;
        d[12] = dvCnpj(d, 12);
        d[13] = dvCnpj(d, 13);
        String s = digitos(d);
        return mascara ? s.substring(0, 2) + "." + s.substring(2, 5) + "." + s.substring(5, 8) + "/" + s.substring(8, 12) + "-" + s.substring(12) : s;
    }

    static boolean cpfValido(String raw) {
        String s = raw.replaceAll("\\D", "");
        if (s.length() != 11) return false;
        int[] d = s.chars().map(c -> c - '0').toArray();
        return !todosIguais(d, 11) && dvCpf(d, 9) == d[9] && dvCpf(d, 10) == d[10];
    }

    static boolean cnpjValido(String raw) {
        String s = raw.replaceAll("\\D", "");
        if (s.length() != 14) return false;
        int[] d = s.chars().map(c -> c - '0').toArray();
        return !todosIguais(d, 14) && dvCnpj(d, 12) == d[12] && dvCnpj(d, 13) == d[13];
    }

    private static int dvCpf(int[] d, int n) {
        int soma = 0;
        for (int i = 0; i < n; i++) soma += d[i] * (n + 1 - i);
        int resto = (soma * 10) % 11;
        return resto == 10 ? 0 : resto;
    }

    private static int dvCnpj(int[] d, int n) {
        int[] pesos = n == 12 ? new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2} : new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int soma = 0;
        for (int i = 0; i < n; i++) soma += d[i] * pesos[i];
        int resto = soma % 11;
        return resto < 2 ? 0 : 11 - resto;
    }

    private static boolean todosIguais(int[] d, int n) {
        for (int i = 1; i < n; i++) if (d[i] != d[0]) return false;
        return true;
    }

    private static String digitos(int[] d) {
        StringBuilder sb = new StringBuilder();
        for (int x : d) sb.append(x);
        return sb.toString();
    }

    // ------------------------------------------------------------------ datas e texto

    /** Dia entre {@code diasAtras} e hoje (relativo a {@code hoje}, para os testes serem estáveis). */
    public static LocalDate dataRecente(Random r, LocalDate hoje, int diasAtras) {
        return hoje.minusDays(r.nextInt(Math.max(1, diasAtras)));
    }

    public static LocalDate nascimento(Random r, LocalDate hoje) {
        return hoje.minusYears(18 + r.nextInt(60)).minusDays(r.nextInt(365));
    }

    /** "São João" -> "Sao Joao". */
    public static String sem(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }
}
