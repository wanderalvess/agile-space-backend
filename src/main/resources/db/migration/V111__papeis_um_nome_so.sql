-- Papel na squad com um nome só. "QA" e "Analista de QA" (e "Developer" e "Desenvolvedor(a)") eram o mesmo papel gravado
-- com grafias diferentes, e as listas de escolha ofereciam os dois. O nome gravado passa a ser "QA" / "Developer"
-- (chaves QA e DEVELOPER, as que o resto do sistema já usa); as telas continuam mostrando "Analista de QA" e
-- "Desenvolvedor(a)" como cargo. Mesma regra do RoleNames.java: comparação EXATA (sem acento nem caixa), nunca "contém".
-- Não mexe em users.role (nível de acesso) nem em users.job_title (cargo, já canônico desde a V95). Idempotente.

CREATE FUNCTION pg_temp.papel_canonico(raw text) RETURNS text
LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE
        WHEN k IN ('qa', 'analista de qa', 'quality assurance') THEN 'QA'
        WHEN k IN ('developer', 'desenvolvedor', 'desenvolvedora', 'desenvolvedor(a)', 'dev') THEN 'Developer'
        ELSE NULL
    END
    FROM (SELECT regexp_replace(
                     translate(lower(btrim(raw)), 'áàâãäéèêëíìîïóòôõöúùûüç', 'aaaaaeeeeiiiiooooouuuuc'),
                     '\s+', ' ', 'g') AS k) t
$$;

UPDATE project_member_roles
   SET role_name = pg_temp.papel_canonico(role_name),
       role_key = upper(pg_temp.papel_canonico(role_name))
 WHERE role_name IS NOT NULL
   AND pg_temp.papel_canonico(role_name) IS NOT NULL
   AND (role_name <> pg_temp.papel_canonico(role_name) OR role_key <> upper(pg_temp.papel_canonico(role_name)));

UPDATE squad_members
   SET role = pg_temp.papel_canonico(role)
 WHERE role IS NOT NULL
   AND pg_temp.papel_canonico(role) IS NOT NULL
   AND role <> pg_temp.papel_canonico(role);

UPDATE invites
   SET role_name = pg_temp.papel_canonico(role_name)
 WHERE role_name IS NOT NULL
   AND pg_temp.papel_canonico(role_name) IS NOT NULL
   AND role_name <> pg_temp.papel_canonico(role_name);

UPDATE link_requests
   SET requested_role_name = pg_temp.papel_canonico(requested_role_name)
 WHERE requested_role_name IS NOT NULL
   AND pg_temp.papel_canonico(requested_role_name) IS NOT NULL
   AND requested_role_name <> pg_temp.papel_canonico(requested_role_name);
