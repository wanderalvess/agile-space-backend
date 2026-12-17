-- Preferencias de notificacao por pessoa (central "Meu espaco > Notificacoes"). Aditiva: so cria tabela nova.
-- Sem linha = padrao do tipo (ligado). So guarda a escolha explicita de DESLIGAR; ao religar a linha e apagada.
CREATE TABLE IF NOT EXISTS notification_preference (
    user_id        VARCHAR(255) NOT NULL,
    tipo           VARCHAR(40)  NOT NULL,
    ativo          BOOLEAN      NOT NULL,
    atualizado_em  TIMESTAMP,
    PRIMARY KEY (user_id, tipo)
);
CREATE INDEX IF NOT EXISTS idx_notification_preference_tipo ON notification_preference (tipo) WHERE NOT ativo;
