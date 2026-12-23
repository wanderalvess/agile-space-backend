-- Meu espaço: passos e data de conclusão no Kanban, notas com título, etiquetas e lembrete, contagem de uso na Biblioteca
-- e a biblioteca da squad. Aditiva: só colunas novas (nulas ou com padrão) e uma tabela nova.

ALTER TABLE user_kanban_cards ADD COLUMN IF NOT EXISTS steps JSONB;
-- Quando a tarefa foi concluída: a coluna Concluído mostra a semana e o resto vira "arquivadas".
ALTER TABLE user_kanban_cards ADD COLUMN IF NOT EXISTS done_at TIMESTAMP;
-- MEU-n criado ao registrar as horas desta tarefa em Meu trabalho.
ALTER TABLE user_kanban_cards ADD COLUMN IF NOT EXISTS work_key VARCHAR(20);
UPDATE user_kanban_cards SET done_at = updated_at WHERE card_status = 'done' AND done_at IS NULL;

ALTER TABLE user_sticky_notes ADD COLUMN IF NOT EXISTS title VARCHAR(255);
ALTER TABLE user_sticky_notes ADD COLUMN IF NOT EXISTS tags JSONB;
-- Horário escolhido pela pessoa, de São Paulo (como o prazo do Kanban).
ALTER TABLE user_sticky_notes ADD COLUMN IF NOT EXISTS reminder_at TIMESTAMP;
ALTER TABLE user_sticky_notes ADD COLUMN IF NOT EXISTS reminder_sent_at TIMESTAMP;
ALTER TABLE user_sticky_notes ADD COLUMN IF NOT EXISTS archived BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX IF NOT EXISTS idx_user_sticky_notes_reminder ON user_sticky_notes (reminder_at)
    WHERE reminder_at IS NOT NULL AND reminder_sent_at IS NULL;

ALTER TABLE user_quick_links ADD COLUMN IF NOT EXISTS use_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE user_quick_links ADD COLUMN IF NOT EXISTS last_used_at TIMESTAMP;
ALTER TABLE user_snippets ADD COLUMN IF NOT EXISTS use_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE user_snippets ADD COLUMN IF NOT EXISTS last_used_at TIMESTAMP;

-- Biblioteca da squad: a liderança mantém, a squad inteira usa.
CREATE TABLE IF NOT EXISTS squad_library_items (
    id              VARCHAR(36)  PRIMARY KEY,
    squad_id        VARCHAR(255) NOT NULL,
    kind            VARCHAR(20)  NOT NULL,   -- ATALHO ou SNIPPET
    title           VARCHAR(255) NOT NULL,
    description     VARCHAR(500),
    url             VARCHAR(2048),
    content         TEXT,
    language        VARCHAR(64),
    created_by      VARCHAR(255),
    created_at      TIMESTAMP    NOT NULL,
    updated_at      TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_squad_library_items_squad ON squad_library_items (UPPER(squad_id));
