-- Aviso de discrepancias por PESSOA (cada um escolhe o que quer receber no sino). Complementa a V116, que e da squad.
-- Aditiva: so cria tabela nova. Uma linha por (squad, pessoa) que ja mexeu nas preferencias. Sem linha = desligado.
CREATE TABLE IF NOT EXISTS discrepancia_aviso_pessoal (
    squad_id              VARCHAR(255) NOT NULL,
    user_id               VARCHAR(255) NOT NULL,
    ativo                 BOOLEAN      NOT NULL DEFAULT FALSE,
    escopo                VARCHAR(10)  NOT NULL DEFAULT 'MEUS',      -- MEUS (itens atribuidos a pessoa) | SQUAD (panorama, so lideranca)
    frequencia            VARCHAR(10)  NOT NULL DEFAULT 'DIARIA',    -- DIARIA | SEMANAL
    dias_semana           VARCHAR(20)  NOT NULL DEFAULT '1,2,3,4,5', -- 1=segunda..5=sexta
    hora                  VARCHAR(5)   NOT NULL DEFAULT '08:00',     -- HH:mm no fuso America/Sao_Paulo
    tipos                 VARCHAR(200) NOT NULL,
    ultimo_dia_processado DATE,
    ultimo_envio_em       TIMESTAMP,
    ultimo_resultado      VARCHAR(300),
    configurado_em        TIMESTAMP,
    PRIMARY KEY (squad_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_discrepancia_aviso_pessoal_ativo ON discrepancia_aviso_pessoal (ativo) WHERE ativo;
