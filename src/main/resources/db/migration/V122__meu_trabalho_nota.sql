-- "Meu trabalho no Jira": a stack (Java, Banco, Delphi) e a observacao que cada pessoa escreve em uma issue em que trabalhou.
-- Sao anotacoes pessoais: so quem escreveu le. As horas vem do Jira na hora e nao sao guardadas aqui.
-- Aditiva: so cria tabela nova.
CREATE TABLE IF NOT EXISTS meu_trabalho_nota (
    id          BIGSERIAL PRIMARY KEY,
    user_id     VARCHAR(255) NOT NULL,
    issue_key   VARCHAR(40)  NOT NULL,
    stack       VARCHAR(20),
    observacao  VARCHAR(500),
    atualizado_em TIMESTAMP,
    CONSTRAINT uq_meu_trabalho_nota UNIQUE (user_id, issue_key)
);
