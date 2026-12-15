-- Feriados da squad (Configuracoes > Datas): cadastrados uma vez por squad, em vez de sprint a sprint no Planejamento.
-- Capacidade, Cronograma, Planejamento e Acompanhamento descontam estes dias. `recurring` = repete todo ano no mesmo dia/mes.
-- Aditiva: so cria tabela e indices; os feriados por plano (sprint_plan_holidays) continuam como estao.
CREATE TABLE IF NOT EXISTS squad_holidays (
    id         VARCHAR(36)  PRIMARY KEY,
    squad_id   VARCHAR(255) NOT NULL REFERENCES squads(id) ON DELETE CASCADE,
    day        DATE         NOT NULL,
    label      VARCHAR(120),
    recurring  BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by VARCHAR(255),
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_squad_holidays_squad_day UNIQUE (squad_id, day)
);
CREATE INDEX IF NOT EXISTS idx_squad_holidays_squad ON squad_holidays (squad_id);
