-- Cockpit da sprint: dados que o sync do Jira já lia e descartava, ou não pedia.
-- Tudo aditivo: colunas novas anuláveis e tabelas novas. Nenhum dado existente muda.

-- 1) Impedimento atual de cada item: Flag do Jira e itens que o bloqueiam ("is blocked by"), ainda abertos.
ALTER TABLE squad_issue_snapshots ADD COLUMN IF NOT EXISTS flagged boolean;
ALTER TABLE squad_issue_snapshots ADD COLUMN IF NOT EXISTS blocked_by text;

-- 2) Foto diária com horas (escopo, entregue, restante) e impedimentos, para o burnup em horas e o "desde ontem".
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS sprint_id varchar(255);
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS scope_estimate_sec bigint;
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS done_estimate_sec bigint;
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS remaining_sec bigint;
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS flagged_issues integer;

-- 3) Transições de cada item (status, sprint, flag), tiradas do changelog do sync completo.
--    Permite: data de entrada em andamento (idade, tempo de ciclo), entrada e saída da sprint (mudança de escopo)
--    e desde quando o item está sinalizado. Uma linha por mudança; repetir o sync não duplica.
CREATE TABLE IF NOT EXISTS squad_issue_transitions (
    id           bigserial PRIMARY KEY,
    squad_id     varchar(255) NOT NULL,
    jira_key     varchar(255) NOT NULL,
    field        varchar(20)  NOT NULL,
    from_value   text,
    to_value     text,
    from_display text,
    to_display   text,
    changed_at   timestamptz  NOT NULL,
    captured_at  timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT ux_squad_issue_transitions UNIQUE (squad_id, jira_key, field, changed_at)
);
CREATE INDEX IF NOT EXISTS idx_squad_issue_transitions_squad_field_at ON squad_issue_transitions (squad_id, field, changed_at);
CREATE INDEX IF NOT EXISTS idx_squad_issue_transitions_squad_key ON squad_issue_transitions (squad_id, jira_key);

-- 4) O que ficou aberto quando a sprint fechou: status e responsável do último sync antes da virada.
CREATE TABLE IF NOT EXISTS squad_sprint_close_items (
    squad_id        varchar(255) NOT NULL,
    sprint_id       varchar(255) NOT NULL,
    jira_key        varchar(255) NOT NULL,
    title           text,
    issue_type      varchar(255),
    status          varchar(255),
    status_category varchar(50),
    assignee_id     varchar(255),
    assignee_name   varchar(255),
    estimate_sec    bigint,
    remaining_sec   bigint,
    closed_at       timestamptz  NOT NULL,
    captured_at     timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (squad_id, sprint_id, jira_key)
);
