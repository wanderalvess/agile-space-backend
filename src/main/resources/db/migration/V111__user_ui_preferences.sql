-- Preferencias de tela por pessoa (ex.: quais paineis aparecem no Resumo da squad). Aditiva: nenhuma tabela existente muda.
CREATE TABLE IF NOT EXISTS user_ui_preferences (
    user_id    VARCHAR(255) NOT NULL,
    pref_key   VARCHAR(80)  NOT NULL,
    pref_value TEXT         NOT NULL,
    updated_at TIMESTAMP    NOT NULL,
    CONSTRAINT pk_user_ui_preferences PRIMARY KEY (user_id, pref_key)
);
