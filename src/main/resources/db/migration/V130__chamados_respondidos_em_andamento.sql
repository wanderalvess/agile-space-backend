-- Chamados que ficaram Abertos embora a última mensagem seja do time: passam para Em andamento, como já acontece com as
-- respostas novas. Não mexe em updated_at para não mudar a ordem da lista.
UPDATE support_tickets t
   SET status = 'IN_PROGRESS'
 WHERE t.status = 'OPEN'
   AND (SELECT r.is_admin FROM support_ticket_replies r WHERE r.ticket_id = t.id ORDER BY r.created_at DESC NULLS LAST LIMIT 1);
