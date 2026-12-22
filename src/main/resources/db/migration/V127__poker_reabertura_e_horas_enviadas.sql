-- Aditiva. Sala reaberta: o encerramento automático da virada do dia conta a reabertura como atividade; sem isso a sala
-- de ontem, reaberta hoje e ainda sem voto, era encerrada de novo em minutos.
ALTER TABLE poker_rooms ADD COLUMN IF NOT EXISTS session_reopened_at VARCHAR(255);

-- Horas que cada envio levou ao Jira: a tela compara com a estimativa atual e avisa quando a tarefa foi revotada depois.
-- Nulas nos envios antigos (não dá para saber).
ALTER TABLE jira_publish_jobs ADD COLUMN IF NOT EXISTS dev_hours DOUBLE PRECISION;
ALTER TABLE jira_publish_jobs ADD COLUMN IF NOT EXISTS qa_hours DOUBLE PRECISION;
