-- "Nosso 2026": a história do ano de cada squad e o Mural da Virada. Aditiva: só cria tabelas novas.
-- Os números não são guardados aqui: são contados na hora, a partir do que o Portal já tem.
CREATE TABLE IF NOT EXISTS nosso_ano_historia (
    id                 VARCHAR(36)  NOT NULL PRIMARY KEY,
    squad_id           VARCHAR(100) NOT NULL,
    ano                INTEGER      NOT NULL,
    ocultos            VARCHAR(200) NOT NULL DEFAULT '',
    destaques          VARCHAR(160),
    desejo             VARCHAR(160),
    compartilhada_em   TIMESTAMP,
    compartilhada_por  VARCHAR(255),
    convite_em         TIMESTAMP,
    atualizada_em      TIMESTAMP    NOT NULL
);
-- squad_id é gravado sempre em maiúsculas.
CREATE UNIQUE INDEX IF NOT EXISTS uk_nosso_ano_historia ON nosso_ano_historia (squad_id, ano);

-- Uma frase por pessoa e por tipo (MOMENTO, OBRIGADO, DESEJO). Só entra na história se a liderança escolher.
CREATE TABLE IF NOT EXISTS nosso_ano_frase (
    id             VARCHAR(36)  NOT NULL PRIMARY KEY,
    squad_id       VARCHAR(100) NOT NULL,
    ano            INTEGER      NOT NULL,
    user_id        VARCHAR(255) NOT NULL,
    tipo           VARCHAR(20)  NOT NULL,
    texto          VARCHAR(140) NOT NULL,
    escolhida      BOOLEAN      NOT NULL DEFAULT FALSE,
    atualizada_em  TIMESTAMP    NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_nosso_ano_frase ON nosso_ano_frase (squad_id, ano, user_id, tipo);

-- Cada reação acende uma estrela no céu do mural. A tela nunca mostra contagem por squad.
CREATE TABLE IF NOT EXISTS nosso_ano_reacao (
    historia_id  VARCHAR(36)  NOT NULL REFERENCES nosso_ano_historia (id) ON DELETE CASCADE,
    user_id      VARCHAR(255) NOT NULL,
    tipo         VARCHAR(20)  NOT NULL,
    criada_em    TIMESTAMP    NOT NULL,
    PRIMARY KEY (historia_id, user_id, tipo)
);

CREATE TABLE IF NOT EXISTS nosso_ano_recado (
    id           VARCHAR(36)  NOT NULL PRIMARY KEY,
    historia_id  VARCHAR(36)  NOT NULL REFERENCES nosso_ano_historia (id) ON DELETE CASCADE,
    user_id      VARCHAR(255) NOT NULL,
    texto        VARCHAR(200) NOT NULL,
    criado_em    TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_nosso_ano_recado ON nosso_ano_recado (historia_id, criado_em);
