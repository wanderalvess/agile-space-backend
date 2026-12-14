-- Designados do Acompanhamento: a lideranca de uma squad libera a tela /acompanhamento (so para ver as horas da squad) a
-- outras pessoas. Nao da liderança, nao recebe os avisos e nao configura o Google Chat. Aditiva: nenhuma tabela existente muda.
CREATE TABLE IF NOT EXISTS acompanhamento_designee (
    id         BIGSERIAL    PRIMARY KEY,
    squad_id   VARCHAR(255) NOT NULL,
    user_id    VARCHAR(255) NOT NULL,
    granted_by VARCHAR(255) NOT NULL,
    granted_at TIMESTAMP    NOT NULL,
    CONSTRAINT uq_acompanhamento_designee UNIQUE (squad_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_acompanhamento_designee_user ON acompanhamento_designee (user_id);
