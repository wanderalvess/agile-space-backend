-- Webhook do Google Chat de cada PESSOA ("Meu Google Chat"): os avisos pessoais passam a chegar tambem num espaco do
-- Chat escolhido por ela (em geral um espaco so dela). A URL e segredo (key + token): a coluna guarda o texto
-- CRIPTOGRAFADO pelo CryptoConverter e a API nunca a devolve inteira.
-- Aditiva: so cria tabela nova. Sem linha = sem Google Chat pessoal.
CREATE TABLE IF NOT EXISTS user_chat_webhook (
    user_id        VARCHAR(255) PRIMARY KEY,
    webhook_url    TEXT         NOT NULL,   -- criptografado
    space_hint     VARCHAR(20),              -- final do id do espaco, so para a tela reconhecer qual espaco esta ligado
    configured_at  TIMESTAMP,
    last_error     VARCHAR(300),             -- ultimo erro de envio (nunca contem a URL)
    last_error_at  TIMESTAMP
);
