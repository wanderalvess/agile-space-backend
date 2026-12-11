-- Horas lançadas no Jira por dia, pessoa e tarefa (painel Acompanhamento e aviso diário de horas).
-- O cache antigo (squad_issue_worklog_cache) guarda só o total por tarefa e autor, sem a data de cada lançamento.
-- Aditiva: não altera nenhuma tabela existente. Guarda por TAREFA para a próxima versão poder somar por tipo de
-- tarefa e cruzar com as estimativas do Poker sem outra migration; a primeira versão soma por pessoa e dia.
CREATE TABLE IF NOT EXISTS squad_worklog_day (
    id           BIGSERIAL    PRIMARY KEY,
    squad_id     VARCHAR(255) NOT NULL,
    work_day     DATE         NOT NULL,
    author_id    VARCHAR(255) NOT NULL,   -- accountId do Jira, em minúsculas
    author_name  VARCHAR(255),
    issue_key    VARCHAR(50)  NOT NULL,
    issue_type   VARCHAR(100),
    seconds      BIGINT       NOT NULL,
    CONSTRAINT uq_squad_worklog_day UNIQUE (squad_id, work_day, author_id, issue_key)
);
CREATE INDEX IF NOT EXISTS idx_squad_worklog_day_squad_day ON squad_worklog_day (squad_id, work_day);

-- Estado da última leitura do Jira por squad: de quando é o dado, que janela de dias ele cobre e se a última
-- tentativa falhou. Sem isso não dá para separar "0h de verdade" de "ainda não li o Jira".
CREATE TABLE IF NOT EXISTS squad_worklog_sync (
    squad_id         VARCHAR(255) PRIMARY KEY,
    synced_at        TIMESTAMP,              -- última leitura que deu certo (nulo = nunca)
    window_from      DATE,
    window_to        DATE,
    last_attempt_at  TIMESTAMP,
    status           VARCHAR(20)  NOT NULL,  -- OK | ERROR
    error            VARCHAR(500)
);
