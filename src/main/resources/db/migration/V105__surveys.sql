-- Pesquisas e feedbacks (clima, ferramenta, entrega, tema livre), com modo de identificação por pesquisa.
-- Aditiva: não altera as tabelas do Radar de clima (health_check_*).
CREATE TABLE IF NOT EXISTS surveys (
    id               VARCHAR(36)  PRIMARY KEY,
    creator_id       VARCHAR(100) NOT NULL,
    title            VARCHAR(255) NOT NULL,
    intro            TEXT,
    subject_kind     VARCHAR(20)  NOT NULL DEFAULT 'free',        -- tool | work | squad | free
    subject_name     VARCHAR(255),
    subject_owner    VARCHAR(255),                                 -- "criado por", só crédito
    identification   VARCHAR(20)  NOT NULL DEFAULT 'anonymous',   -- anonymous | confidential | identified
    status           VARCHAR(20)  NOT NULL DEFAULT 'open',        -- open | closed
    min_responses    INTEGER      NOT NULL DEFAULT 5,
    invited_count    INTEGER,
    closes_at        TIMESTAMP,
    created_at       TIMESTAMP    NOT NULL DEFAULT NOW(),
    closed_at        TIMESTAMP,
    questions        JSONB        NOT NULL DEFAULT '[]'::jsonb,
    report_viewer_ids JSONB       NOT NULL DEFAULT '[]'::jsonb
);
CREATE INDEX IF NOT EXISTS idx_surveys_creator ON surveys (creator_id, created_at DESC);

-- Respostas. respondent_id fica NULO na pesquisa anônima (o servidor nunca o recebe nem o grava).
-- Só o dia do envio é guardado (sem hora), para a série "respostas por dia" sem permitir correlação por horário.
CREATE TABLE IF NOT EXISTS survey_responses (
    id            VARCHAR(36)  PRIMARY KEY,
    survey_id     VARCHAR(36)  NOT NULL REFERENCES surveys (id) ON DELETE CASCADE,
    respondent_id VARCHAR(100),
    submitted_day DATE         NOT NULL,
    answers       JSONB        NOT NULL DEFAULT '[]'::jsonb
);
CREATE INDEX IF NOT EXISTS idx_survey_responses_survey ON survey_responses (survey_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_survey_responses_respondent ON survey_responses (survey_id, respondent_id) WHERE respondent_id IS NOT NULL;

-- Recibo anti-duplicidade da pesquisa anônima: só (pesquisa, hash do token do navegador).
-- Propositalmente SEM referência à resposta e SEM data/hora: não dá para ligar um recibo a uma resposta.
CREATE TABLE IF NOT EXISTS survey_receipts (
    id        VARCHAR(100) PRIMARY KEY,
    survey_id VARCHAR(36)  NOT NULL REFERENCES surveys (id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_survey_receipts_survey ON survey_receipts (survey_id);
