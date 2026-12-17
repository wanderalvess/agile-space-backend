-- Avisos pessoais ("Lembrete de horas", "Meus itens parados", "Resumo semanal"): cada pessoa liga o que quer receber,
-- no horario e (quando faz sentido) no dia que escolher. Nascem DESLIGADOS: sem linha = sem aviso.
-- Aditiva: so cria tabela nova.
CREATE TABLE IF NOT EXISTS personal_alert (
    id                   BIGSERIAL PRIMARY KEY,
    user_id              VARCHAR(255) NOT NULL,
    tipo                 VARCHAR(30)  NOT NULL,   -- LEMBRETE_HORAS | MEUS_PARADOS | RESUMO_SEMANAL
    ativo                BOOLEAN      NOT NULL DEFAULT FALSE,
    hora                 VARCHAR(5),               -- HH:mm no fuso de Sao Paulo
    dia_semana           INTEGER,                  -- 1 (seg) a 5 (sex); so o resumo semanal usa
    limite_dias          INTEGER,                  -- so "itens parados": a partir de quantos dias
    ultimo_dia_processado DATE,
    ultimo_envio_em      TIMESTAMP,
    ultimo_resultado     VARCHAR(300),
    configurado_em       TIMESTAMP,
    CONSTRAINT uq_personal_alert UNIQUE (user_id, tipo)
);
CREATE INDEX IF NOT EXISTS idx_personal_alert_ativo ON personal_alert (ativo) WHERE ativo;
