-- Fotos da sprint: o que estava nela no primeiro e no último dia, para comparar o que entrou, o que saiu
-- e quais estimativas mudaram. Tudo aditivo: duas tabelas novas, nenhum dado existente muda.

-- Uma linha por foto (squad + sprint + tipo). Existe mesmo quando a sprint estava vazia.
CREATE TABLE IF NOT EXISTS squad_sprint_photos (
    squad_id     varchar(255) NOT NULL,
    sprint_id    varchar(255) NOT NULL,
    kind         varchar(10)  NOT NULL,
    sprint_name  varchar(255),
    sprint_start varchar(40),
    sprint_end   varchar(40),
    item_count   integer      NOT NULL DEFAULT 0,
    captured_at  timestamptz  NOT NULL,
    CONSTRAINT pk_squad_sprint_photos PRIMARY KEY (squad_id, sprint_id, kind),
    CONSTRAINT ck_squad_sprint_photos_kind CHECK (kind IN ('START', 'END'))
);

-- Os itens de cada foto, como estavam na hora.
CREATE TABLE IF NOT EXISTS squad_sprint_photo_items (
    squad_id        varchar(255) NOT NULL,
    sprint_id       varchar(255) NOT NULL,
    kind            varchar(10)  NOT NULL,
    jira_key        varchar(255) NOT NULL,
    title           text,
    issue_type      varchar(255),
    status          varchar(255),
    status_category varchar(40),
    assignee_name   varchar(255),
    estimate_sec    bigint,
    CONSTRAINT pk_squad_sprint_photo_items PRIMARY KEY (squad_id, sprint_id, kind, jira_key)
);
