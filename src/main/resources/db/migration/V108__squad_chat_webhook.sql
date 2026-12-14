-- Webhook de entrada do Google Chat de cada squad: os avisos de horas do Jira e de entregas com dono único passam a
-- chegar também num espaço do Chat (além do sino). A URL é segredo (key + token): a coluna guarda o texto CRIPTOGRAFADO
-- pelo CryptoConverter, e a API nunca a devolve inteira.
-- Aditiva: não altera nenhuma tabela existente. Uma linha por squad que ligou o aviso; sem linha = sem Google Chat.
CREATE TABLE IF NOT EXISTS squad_chat_webhook (
    squad_id         VARCHAR(255) PRIMARY KEY,
    webhook_url      TEXT         NOT NULL,   -- criptografado
    space_hint       VARCHAR(20),              -- final do id do espaço, só para a tela reconhecer qual espaço está ligado
    configured_by    VARCHAR(255),
    configured_at    TIMESTAMP,
    last_digest_day  DATE,                     -- último dia útil de horas já enviado ao Chat (não repete após reinício)
    last_risk_key    VARCHAR(100),             -- última assinatura de entregas com dono único já enviada
    last_error       VARCHAR(300),             -- último erro de envio (nunca contém a URL)
    last_error_at    TIMESTAMP
);
