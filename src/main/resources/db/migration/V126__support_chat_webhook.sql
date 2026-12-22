-- Webhook do Google Chat da equipe de SUPORTE: chamado novo, resposta de quem abriu e reabertura passam a chegar tambem
-- num espaco do Chat escolhido por um administrador. A URL e segredo (key + token): a coluna guarda o texto
-- CRIPTOGRAFADO pelo CryptoConverter e a API nunca a devolve.
-- Aditiva: so cria tabela nova, com no maximo uma linha (id = 'SUPORTE'). Sem linha = sem aviso no Chat.
CREATE TABLE IF NOT EXISTS support_chat_webhook (
    id             VARCHAR(20)  PRIMARY KEY,
    webhook_url    TEXT         NOT NULL,   -- criptografado
    space_hint     VARCHAR(20),              -- final do id do espaco, so para a tela reconhecer qual espaco esta ligado
    configured_by  VARCHAR(255),
    configured_at  TIMESTAMP,
    last_error     VARCHAR(300),             -- ultimo erro de envio (nunca contem a URL)
    last_error_at  TIMESTAMP
);
