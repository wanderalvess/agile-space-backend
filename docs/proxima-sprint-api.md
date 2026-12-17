# Próxima sprint: as horas cabem nas pessoas?

Para a liderança conferir, **antes da sprint começar**, se as horas estimadas nas issues da próxima sprint do quadro cabem na capacidade das pessoas. Substitui o uso do JiraDash para "horas alocadas de Dev e QA e as issues". A tela é Métricas › Por papel › **Próxima sprint** no frontend.

## Leitura

`GET /api/squads/{squadId}/proxima-sprint` (só liderança da squad; outro perfil recebe 403).

- A próxima sprint é a futura mais próxima do quadro (`SprintPlanJiraService.nextSprint`). As issues vêm do Jira **na hora**, com o token da própria pessoa (`sprint = <id>`, até 500 issues; acima disso `truncado: true`). Nada é gravado no Jira nem no banco.
- Falta de board, de token ou de domínio devolve 400 com a mensagem; falha do Jira devolve 502.
- **Horas** = estimativa original **própria** de cada issue (`timeoriginalestimate`, a mesma regra do cockpit da sprint ativa); pai e subtarefa não se somam duas vezes. Issue sem estimativa conta em `itensSemEstimativa`, nunca como zero escondido. Sem responsável vira o grupo "Sem responsável"; quem não está no cadastro da squad vira "Fora do time".
- **Papel** vem do cadastro da squad (`squad_members.role`, nome canônico). Quem não lança horas (PO, Agile Master, PL, SME) não tem capacidade.
- Resposta: `sprint`, `horasTotais`, `capacidadeH`, `cargaPct`, `diasUteis`, `papeis[]` (com `capacidadeH`, `cargaPct` e `detalhe[]` por pessoa: `horas`, `itens`, `capacidadeH`, `cargaPct`, `sinal`, `cap`) e `itens[]`.

## Capacidade da pessoa

Quem tem **dias preenchidos** para a sprint (ou herdados de uma sprint anterior, mesma herança do Sprint Planner) usa `(diasCodificacaoTeste + diasRegressivo) × horasProdutivas`, como na planilha da liderança. Sem dias, calcula `horas por dia × dias úteis do período`, sem feriados da squad e sem as ausências cadastradas. `cap.origem` diz qual: `informada`, `herdada` ou `calculada`. Sem datas na sprint do Jira não há capacidade (`capacidadeH` nulo).

`sinal` por pessoa: `folga` (carga abaixo de 60%), `acima da capacidade` (acima de 100%), `sobrecarga` (acima de 120%).

## Preenchimento

`PUT /api/squads/{squadId}/proxima-sprint/pessoas/{contaId}` com `{ "sprintId", "diasCodTeste", "diasRegressivo", "horasPorDia" }` (só liderança). Grava em `squad_person_config` (chave `squadId_sprintId_conta`), o mesmo lugar do Sprint Planner, com a mesma validação (dias 0 a 31, horas 0 a 24 com até 2 casas). A pessoa precisa ser do time da squad. Responde com a tela já recalculada. Dias 0 e 0 voltam ao cálculo pelo calendário.

## Cartões do Meu painel (aba Resumo)

Três cartões só da liderança, na mesma forma dos demais (`GET /api/squads/{squadId}/resumo/cartoes/{cardId}`):

- `progresso-horas`: % das horas estimadas já entregues (retrato diário), com variação e meta.
- `sem-apontamento`: quem não lançou horas no último dia útil (feriado e folga não contam); `sem-dado` quando esse dia é anterior ao início da sprint. Implementado em `SquadPainelService`.
- `capacidade`: carga de cada pessoa (a do cockpit da sprint), destacando quem passa de 120%.
