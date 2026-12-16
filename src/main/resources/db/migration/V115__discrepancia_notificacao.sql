-- Registro de quem pediu para notificar no Jira uma discrepância (comentário na issue) e quando.
-- Aditiva. Serve de trilha e de trava: a mesma issue + tipo não é notificada de novo em 24 h.
CREATE TABLE IF NOT EXISTS discrepancia_notificacao (
    id          VARCHAR(36)  PRIMARY KEY,
    squad_id    VARCHAR(100) NOT NULL,
    jira_key    VARCHAR(40)  NOT NULL,
    tipo        VARCHAR(40)  NOT NULL,
    texto       TEXT,
    comment_id  VARCHAR(60),
    solicitante VARCHAR(100),
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_discrepancia_notificacao_chave ON discrepancia_notificacao (squad_id, jira_key, tipo, created_at);
