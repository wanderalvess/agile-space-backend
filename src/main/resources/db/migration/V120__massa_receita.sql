-- Receitas de massa de dados (DevTools > Massa de Dados > Tabelas): o DDL colado e as escolhas de cada coluna, salvos
-- por squad para o time gerar o mesmo tipo de massa de novo (pela tela, pela API v1 ou pelo MCP).
-- Aditiva: so cria tabela nova. O DDL e estrutura de tabelas (nao ha dado de cliente aqui).
CREATE TABLE IF NOT EXISTS massa_receita (
    id             VARCHAR(36)  PRIMARY KEY,
    squad_id       VARCHAR(255) NOT NULL,
    nome           VARCHAR(120) NOT NULL,
    descricao      VARCHAR(500),
    ddl            TEXT         NOT NULL,
    config         TEXT         NOT NULL,   -- JSON: tabelas (nome, quantidade, regras) e opcoes
    criado_por     VARCHAR(255),
    criado_em      TIMESTAMP    NOT NULL,
    atualizado_por VARCHAR(255),
    atualizado_em  TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_massa_receita_squad ON massa_receita (squad_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_massa_receita_squad_nome ON massa_receita (squad_id, LOWER(nome));
