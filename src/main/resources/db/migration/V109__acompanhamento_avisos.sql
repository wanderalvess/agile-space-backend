-- Preferencias de aviso do gestor (painel Acompanhamento). Cada pessoa da lideranca escolhe, por squad, se quer no
-- sino o aviso diario de horas e o aviso de entregas com dono unico, e se prefere UM aviso so por dia juntando as squads.
-- Sem linha = tudo ligado e um aviso por squad (o comportamento de antes): nada muda para quem nunca mexeu.
-- Aditiva: nao altera nenhuma tabela existente.
CREATE TABLE IF NOT EXISTS user_acompanhamento_pref (
    id           BIGSERIAL    PRIMARY KEY,
    user_id      VARCHAR(255) NOT NULL,
    squad_id     VARCHAR(255) NOT NULL,
    hours_digest BOOLEAN      NOT NULL DEFAULT TRUE,   -- aviso diario de horas no sino
    risk_alert   BOOLEAN      NOT NULL DEFAULT TRUE,   -- aviso de entregas que dependem de uma pessoa so
    updated_at   TIMESTAMP,
    CONSTRAINT uq_user_acompanhamento_pref UNIQUE (user_id, squad_id)
);
CREATE INDEX IF NOT EXISTS idx_user_acompanhamento_pref_squad ON user_acompanhamento_pref (squad_id);

CREATE TABLE IF NOT EXISTS user_acompanhamento_setting (
    user_id      VARCHAR(255) PRIMARY KEY,
    consolidate  BOOLEAN      NOT NULL DEFAULT FALSE,  -- um aviso de horas por dia com todas as squads
    updated_at   TIMESTAMP
);
