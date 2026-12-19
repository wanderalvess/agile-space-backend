-- Aviso diario das acoes da sprint ("O que fazer agora" do Resumo da squad): a lideranca liga por squad, escolhe a hora
-- e os canais (Google Chat da squad e/ou sino da lideranca). So sai quando aparece acao que nao estava na ultima leitura.
-- Aditiva: tabela nova, nada muda nas existentes.
CREATE TABLE IF NOT EXISTS acoes_aviso_config (
    squad_id              VARCHAR(255) PRIMARY KEY,
    ativo                 BOOLEAN      NOT NULL DEFAULT FALSE,
    hora                  VARCHAR(5)   NOT NULL DEFAULT '09:00',
    canal_chat            BOOLEAN      NOT NULL DEFAULT TRUE,
    canal_sino            BOOLEAN      NOT NULL DEFAULT TRUE,
    configurado_por       VARCHAR(255),
    configurado_em        TIMESTAMP,
    ultimo_dia_processado DATE,
    ultimo_envio_em       TIMESTAMP,
    ultimo_resultado      VARCHAR(300),
    -- ids das acoes da ultima leitura (uma por linha): a proxima so avisa o que nao esta aqui
    ultimas_acoes         TEXT
);
