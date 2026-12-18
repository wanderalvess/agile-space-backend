-- "Meu trabalho": tarefas que a pessoa fez fora do Jira (apoio, reunião, estudo...), com um identificador proprio
-- por pessoa (MEU-1, MEU-2...), para ficarem na mesma lista das issues. Sao so dela: ninguem mais le.
-- Aditiva: so cria tabela nova.
CREATE TABLE IF NOT EXISTS meu_trabalho_manual (
    id            BIGSERIAL PRIMARY KEY,
    user_id       VARCHAR(255) NOT NULL,
    numero        INTEGER      NOT NULL,
    titulo        VARCHAR(200) NOT NULL,
    data          DATE         NOT NULL,
    horas         NUMERIC(6,1) NOT NULL DEFAULT 0,
    stack         VARCHAR(20),
    observacao    VARCHAR(500),
    criado_em     TIMESTAMP,
    atualizado_em TIMESTAMP,
    CONSTRAINT uq_meu_trabalho_manual UNIQUE (user_id, numero)
);
CREATE INDEX IF NOT EXISTS ix_meu_trabalho_manual_data ON meu_trabalho_manual (user_id, data);
