-- Permissões por conta (Fase 3 dos papéis): o que a pessoa pode fazer fora de uma squad, dado por um administrador.
-- Antes isso vinha do cargo (users.job_title); o cargo passa a ser só um rótulo calculado do papel na squad.
-- Aditiva: não altera tabelas existentes.
CREATE TABLE IF NOT EXISTS user_permissions (
    user_id     VARCHAR(255) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    permission  VARCHAR(50)  NOT NULL,
    granted_by  VARCHAR(255),
    granted_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, permission)
);

-- Ninguém perde o que tem hoje: quem pode criar equipes pelo cargo (Agile Master, Scrum Master, People Lead) ganha a
-- permissão explícita. Quem pode pelo papel de gestão numa squad continua podendo sem ela.
INSERT INTO user_permissions (user_id, permission, granted_by, granted_at)
SELECT u.id, 'CRIAR_EQUIPES', 'migracao-V107', NOW()
  FROM users u
 WHERE lower(btrim(coalesce(u.job_title, ''))) IN ('agile master', 'scrum master', 'people lead')
ON CONFLICT DO NOTHING;
