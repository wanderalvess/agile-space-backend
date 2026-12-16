-- Aviso automatico de discrepancias da sprint: configuracao por squad (frequencia, dias, hora, tipos, canais) e o
-- controle do ultimo envio. Aditiva: so cria tabela nova. Uma linha por squad que ja mexeu na configuracao.
CREATE TABLE IF NOT EXISTS discrepancia_aviso_config (
    squad_id             VARCHAR(255) PRIMARY KEY,
    ativo                BOOLEAN      NOT NULL DEFAULT FALSE,
    frequencia           VARCHAR(10)  NOT NULL DEFAULT 'DIARIA',   -- DIARIA | SEMANAL
    dias_semana          VARCHAR(20)  NOT NULL DEFAULT '1,2,3,4,5', -- 1=segunda..5=sexta, separados por virgula
    hora                 VARCHAR(5)   NOT NULL DEFAULT '08:00',     -- HH:mm no fuso America/Sao_Paulo
    tipos                VARCHAR(200) NOT NULL,                     -- tipos de discrepancia, separados por virgula
    canal_chat           BOOLEAN      NOT NULL DEFAULT TRUE,
    canal_sino           BOOLEAN      NOT NULL DEFAULT TRUE,
    configurado_por      VARCHAR(255),
    configurado_em       TIMESTAMP,
    ultimo_dia_processado DATE,       -- janela ja avaliada (com ou sem envio): evita reavaliar/duplicar no mesmo dia
    ultimo_envio_em      TIMESTAMP,   -- so quando algo foi realmente enviado
    ultimo_resultado     VARCHAR(300) -- resumo do ultimo processamento (nunca contem URL de webhook)
);
