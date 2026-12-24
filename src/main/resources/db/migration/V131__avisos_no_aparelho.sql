-- Avisos no aparelho (Web Push). Aditiva: só cria tabelas novas.
-- Cada linha é um navegador (celular ou computador) em que a pessoa ligou "Receber neste aparelho".
-- endpoint é o endereço que o serviço de push do navegador deu; um aparelho pertence a uma pessoa por vez.
CREATE TABLE IF NOT EXISTS push_subscription (
    id            VARCHAR(36)  NOT NULL PRIMARY KEY,
    user_id       VARCHAR(255) NOT NULL,
    endpoint      VARCHAR(1000) NOT NULL,
    p256dh        VARCHAR(120) NOT NULL,
    auth          VARCHAR(40)  NOT NULL,
    aparelho      VARCHAR(80)  NOT NULL,
    criado_em     TIMESTAMP    NOT NULL,
    ultimo_envio  TIMESTAMP,
    ultimo_erro   VARCHAR(200)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_push_subscription_endpoint ON push_subscription (endpoint);
CREATE INDEX IF NOT EXISTS idx_push_subscription_user ON push_subscription (user_id);

-- Quais tipos de aviso vão ao aparelho. Sem linha = padrão do tipo (catálogo).
CREATE TABLE IF NOT EXISTS push_preference (
    user_id        VARCHAR(255) NOT NULL,
    tipo           VARCHAR(40)  NOT NULL,
    ativo          BOOLEAN      NOT NULL,
    atualizado_em  TIMESTAMP,
    PRIMARY KEY (user_id, tipo)
);
