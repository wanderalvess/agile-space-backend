-- Marca o que foi gravado já sem somar história e subtarefas em dobro. Aditivo: as linhas antigas ficam como estão
-- (sem a marca) e são convertidas só na leitura.
ALTER TABLE squad_daily_snapshots ADD COLUMN IF NOT EXISTS horas_unicas boolean;
ALTER TABLE squad_sprint_photos ADD COLUMN IF NOT EXISTS horas_unicas boolean;
