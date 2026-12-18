# Acompanhamento: horas do Jira por pessoa e dia

Painel para quem lidera squads: horas lançadas no Jira por pessoa e por dia útil, quem ficou com 0h e o hábito de lançamento. A tela é `/acompanhamento` no frontend.

## Endpoint

`GET /api/me/acompanhamento?dias=5` (autenticado; `dias` de 1 a 10, padrão 5; a tela usa 5 e 10).

- A lista de squads vem **sempre dos vínculos da pessoa logada** (`MembershipService.membershipsOf`, vínculos com `leadership`, diretos ou por tribo/segmento). Nenhum parâmetro escolhe squad.
- Só aparece gente do cadastro da squad (`squad_members` sem `squad_member_exclusions`). Quem lançou nas tarefas da squad e não está no cadastro vem somente em `outsiders` (total e nomes), nunca como linha da tabela.
- Quem não lidera nada recebe `squads: []`.
- **Administrador** (`users.role = ADMIN`) vê **todas as squads que têm projeto do Jira**, sem precisar de vínculo de liderança (decisão de 2026-12-14; antes ficava vazio). Só leitura: ligar o Google Chat continua sendo da liderança da squad. A leitura do Jira segue a ordem de sempre (token de quem abriu a tela, ou seja, o do próprio admin, depois o de quem sincroniza a squad e o da liderança); sem nenhum token utilizável a squad volta `NO_TOKEN`. A leitura só acontece quando o dado guardado tem mais de 30 minutos, e o aviso diário das 07:30 já deixa as squads atualizadas pela manhã.
- Resposta com `Cache-Control: no-store`.

```jsonc
{
  "generatedAt": "2026-12-10T09:00:00-03:00",
  "zone": "America/Sao_Paulo",
  "days": ["2026-12-03", "2026-12-04", "2026-12-07", "2026-12-08", "2026-12-09"], // dias úteis, hoje fora
  "squads": [{
    "squadId": "DDWMISSI", "name": "...", "jiraProjectKey": "DDWMISSI",
    "status": "OK",            // OK | STALE | REFRESHING | NO_TOKEN | NO_JIRA | ERROR
    "asOf": "2026-12-10T08:12:00-03:00", "message": null,
    "people": [{
      "accountId": "...", "name": "...", "capacityHoursPerDay": 6.0,
      "hours": [6.0, 0.0, null, 3.5, 6.0],   // uma por dia; null = não lido (NUNCA 0h por falha)
      "total": 15.5, "habit": "DAILY",        // DAILY | BATCH | IRREGULAR | NONE | UNKNOWN
      "zeroStreak": 0                         // dias úteis seguidos com 0h até o último dia
    }],
    "outsiders": { "totalHours": 4.0, "people": [{ "name": "...", "hours": 4.0 }] }
  }]
}
```

### Blocos da V2 (todos opcionais; vazios quando não há dado)

- `people[].byType` e `squads[].byType`: horas por tipo de tarefa no período mostrado (do `issue_type` dos lançamentos; tipo ausente vira "Sem tipo"; maior primeiro).
- `squads[].sprint` (`name`, `syncedAt`) e `people[].sprint`: tarefas da **sprint ativa** (`squad.activeSprintId`), lidas da tabela de tarefas da sprint (`squad_issue_snapshot`), sem ir ao Jira de novo. Só as tarefas "folha" entram (a tarefa-pai guarda a soma das filhas). Entregues = categoria `done`; a comparação estimado x lançado só usa as que têm estimativa (`doneWithoutEstimate` conta as outras). `doneOverEstimate` = entregues em que o lançado passou do estimado. O lançado é o total da tarefa, de qualquer autor e dia, não só do período.
- `squads[].risks` e `people[].soleOwnerOf`: entregas (tarefa-pai) da sprint com pelo menos 2 tarefas abertas em que uma pessoa tem 80% ou mais do que falta (mínimo de 8h restantes; sem nenhuma estimativa, conta tarefas abertas, mínimo 3, e `remainingHours` vem 0). Ordenadas pela chave da entrega. É aviso para pensar em apoio, não medida de pessoa.
- Falha ao ler a sprint não derruba a tabela: o bloco só vem vazio e `sprint` nulo.
- O resumo para o 1:1 é montado no frontend a partir desses campos (texto para copiar, só fatos e perguntas abertas).

### Blocos da V3 (todos opcionais; vazios ou nulos quando não há dado)

- **Feriados e ausências** (`SquadCalendarService`, lidos do Sprint Planner: planos de sprint da squad que cobrem os dias): `people[].marks` tem uma posição por item de `days` (`null` = dia normal; `{kind: HOLIDAY|ABSENCE, label, day}`; lista vazia = a squad não tem calendário) e `squads[].holidays` lista os feriados dos dias mostrados. Só ausência de **dia inteiro** entra (a parcial, com horas por dia, não). Dia marcado com 0h não conta em `zeroStreak` nem em `habit` (período todo marcado vira `AWAY`); dia marcado em que a pessoa lançou continua contando como lançamento. A tela mostra "Feriado"/"Ausente" no lugar do 0h laranja. Sem planner na squad, nada muda. Falha ao ler o calendário devolve vazio, nunca derruba a tabela.
- **`squads[].trend`**: últimos 5 dias úteis contra os 5 anteriores (horas da squad e % de dias com lançamento sobre os dias esperados, sem feriado nem ausência). Só pessoas do cadastro e só da squad inteira, nunca por pessoa. `null` quando a leitura guardada não cobre os 10 dias úteis.
- **`squads[].progress`**: andamento da sprint ativa. `work` soma a squad toda (inclui tarefas sem responsável), `workDonePercent` = estimativa entregue sobre (entregue + restante), `timeElapsedPercent` = dias úteis já passados sobre o total (sem fim de semana nem feriado da squad), `businessDaysRemaining` conta hoje, `remainingCapacityHours` = capacidade cadastrada x dias úteis que faltam, descontadas as ausências (null se ninguém tem capacidade). As datas vêm do plano do Sprint Planner ligado a `squad.activeSprintId`; sem plano, datas, dias, tempo e capacidade vêm nulos e só o trabalho aparece.
- **Aviso do sino com feriado e ausência**: o aviso diário não sai em feriado da squad; quem estava ausente no dia aparece como "ausente" em vez de 0h.
- **Aviso de entrega com dono único**: junto do aviso diário, a liderança recebe uma notificação quando a sprint ativa tem entregas que dependem de uma pessoa só (mesmo critério de `risks`). Chave de repetição `SPRINT_RISK:{squad}:{sprint}:{assinatura das entregas e donos}`: o mesmo conjunto não avisa de novo; conjunto novo avisa. Texto neutro, "para pensar em apoio".

Pessoas em **ordem alfabética**. O backend não ordena nem pontua por horas: horas lançadas mostram o hábito de lançar, não produtividade.

## Google Chat da squad (webhook de entrada)

A liderança liga um espaço do Google Chat por squad; o aviso diário de horas e o aviso de entregas com dono único passam a chegar também lá (o sino continua). **O espaço precisa ser só da liderança**: o webhook posta no espaço inteiro, então todo membro dele vê as horas de cada pessoa.

Rotas (só quem tem liderança da squad; a lista vem dos vínculos de quem chama; resposta `Cache-Control: no-store`):

- `GET /api/me/acompanhamento/chat`: uma entrada por squad liderada: `{squadId, configured, spaceHint, lastDigestDay, lastError, lastErrorAt}`.
- `PUT /api/me/acompanhamento/chat/{squadId}` com `{"url": "https://chat.googleapis.com/v1/spaces/ESPACO/messages?key=...&token=..."}`: valida e grava (troca o webhook se já houver; recomeça o controle do que já foi enviado). `400` com o motivo se a URL não serve; `403` se a pessoa não lidera a squad.
- `DELETE /api/me/acompanhamento/chat/{squadId}`: remove (`204`).
- `POST /api/me/acompanhamento/chat/{squadId}/teste`: posta uma frase fixa no espaço ("os avisos da squad X (horas, entregas de dono único e discrepâncias da sprint) passarão a chegar neste espaço"; nome que já começa com "Squad" não repete a palavra). `404` sem webhook, `429` se houve outro teste há menos de 10 s, `424` com o motivo se o Chat recusou (4xx de propósito: só o texto das 4xx chega ao navegador).

Segurança da URL (`key` e `token` são segredo): guardada **criptografada** em `squad_chat_webhook.webhook_url` (V108, mesmo `CryptoConverter` dos tokens do Jira, chave `APP_ENCRYPTION_SECRET`); a API nunca a devolve, só `spaceHint` (final do id do espaço); nenhum log nem mensagem de erro a repete. Como quem cola a URL é liderança de squad e não admin, o servidor só aceita `https://chat.googleapis.com/v1/spaces/{id}/messages?key=..&token=..` (host em `app.google-chat.allowed-hosts` / `GOOGLE_CHAT_ALLOWED_HOSTS`; `http` e porta só para `localhost`/`127.0.0.1` quando listado, para teste local) e nunca segue redirecionamento.

Envio (`GoogleChatClient`, `SquadChatService`): POST JSON `{"text": ...}`; no máximo 1 envio por segundo por espaço (cota do Chat); 429, 5xx e falha de rede são repetidos até 3 vezes com espera crescente, 4xx não. Falha do Chat só vira `last_error` (sem URL) e nunca derruba o sino nem as outras squads. O último dia de horas e a última assinatura de risco enviados ficam em `last_digest_day` e `last_risk_key`: reiniciar o backend depois das 07:30 não repete a mensagem. Em feriado da squad nada vai ao Chat. Texto: lista inteira em ordem alfabética, "ausente" no lugar de 0h, sem ranking, em *negrito* do Chat; o link "Abrir o painel" só aparece se `APP_PUBLIC_URL` (`app.public-url`) estiver definido.

## De onde vêm os dados

- Tabela `squad_worklog_day` (V106): horas por **squad, dia, autor e tarefa** (com tipo da tarefa, para uma próxima versão somar por tipo e cruzar com o Poker sem outra migration). `squad_worklog_sync` guarda de quando é o dado, a janela que ele cobre e se a última tentativa falhou.
- `SquadHoursService` lê o Jira com JQL `worklogDate` (uma busca paginada por squad cobrindo os últimos 10 dias úteis, não uma por dia), grava a janela em transação (`SquadWorklogStore`) e só volta ao Jira quando o dado tem mais de `app.acompanhamento.refresh-ttl-minutes` (padrão 30). Uma atualização por squad por vez (trava); squads atualizam em paralelo (3 threads).
- A busca do Jira devolve só os 20 primeiros lançamentos de cada tarefa: quando `worklog.total` é maior, lê todos em `/issue/{key}/worklog`.
- Token: o de quem abriu a tela; senão o de quem sincroniza a squad (se for liderança); senão o de outro líder; por último o de quem sincroniza. Quem aparece nas horas não precisa de token. Falha do Jira não apaga o dado antigo: a squad volta `STALE` com `asOf`.
- O dia é a data do `started` do lançamento no fuso `app.jira-hours-digest.zone` (padrão America/Sao_Paulo). Sábado e domingo ficam fora; feriados só pelo calendário do Sprint Planner (V3).
- O aviso diário do sino (`JiraHoursDigestService`) usa a mesma leitura e a mesma tabela, em ordem alfabética, e o link da notificação leva a `/acompanhamento`.

## Limites conhecidos

- Só lança por tarefas do projeto da squad (`project = KEY`); horas em tarefas de outros projetos não entram.
- Feriados e ausências só existem quando lançados no Sprint Planner (por plano de sprint). Fora disso, 0h pode ser férias, folga ou reunião (a tela diz isso).
- Lançamentos tardios mudam dias passados; por isso a janela de 10 dias úteis é sempre relida.

## Avisos do gestor e "Enviar agora" (V109)

Cada pessoa da liderança escolhe o que recebe **no sino**; o Google Chat segue sendo da squad (liga ou desliga pelo webhook). Sem escolha gravada = tudo ligado e um aviso por squad, como antes. Só quem lidera a squad lê ou muda (admin sem liderança recebe lista vazia). Respostas com `Cache-Control: no-store`.

- `GET /api/me/acompanhamento/avisos`: `{consolidate, squads: [{squadId, key, name, hoursDigest, riskAlert}]}`, só as squads que a pessoa lidera e que têm projeto do Jira.
- `PUT /api/me/acompanhamento/avisos` com `{consolidate?, squads?: [{squadId, hoursDigest?, riskAlert?}]}`: muda só o que veio; squad que a pessoa não lidera é ignorada. Devolve o mesmo formato do `GET`.
  - `hoursDigest`: aviso diário de horas no sino. `riskAlert`: aviso de entregas que dependem de uma pessoa só.
  - `consolidate`: um aviso de horas por dia juntando as squads ("Horas no Jira — 3 squads", com quem ficou com 0h em cada uma; chave `JIRA_HOURS_ALL:{userId}:{dia}`). Quem lidera só uma squad recebe o aviso normal dela.
- `POST /api/me/acompanhamento/avisos/{squadId}/enviar-agora`: relê o Jira, avisa **só quem pediu** no sino ("atualizado às HH:mm") e posta no Google Chat da squad (se houver), **sem** o controle de "uma vez por dia" e sem mexer no dia já enviado às 07:30. Mostra o dia útil anterior, o mesmo do aviso diário. Resposta: `{day, people, chat: SENT|NOT_CONFIGURED|FAILED, at}`. Erros (sempre 4xx, para o texto chegar ao navegador): 403 não lidera; 409 sem projeto do Jira, feriado no último dia útil ou sem pessoas com conta do Jira; 424 sem token do Jira; 429 intervalo de 60 s por pessoa e squad.

## Designados: a liderança libera a tela a outras pessoas (V110)

Os gestores podem querer que outra pessoa faça o serviço de acompanhar as horas. A liderança de uma squad **designa** alguém, e essa pessoa passa a ver o `/acompanhamento` daquela squad, **só para ver**: não vira liderança, não recebe os avisos do sino, não configura o Google Chat, não usa o "Enviar status agora" e não designa outras pessoas. Quem lidera a squad não precisa ser designado (409). Cada squad aceita até 10 designados.

- `GET /api/me/acompanhamento/designados`: uma entrada por squad que a pessoa lidera e que tem projeto do Jira: `{squadId, key, name, designees: [{userId, name, email, grantedByName, grantedAt, outsideSquad}], candidates: [{userId, name, email}]}`. `outsideSquad`: o designado não tem vínculo nesta squad (foi liberado pelo e-mail). `candidates` são pessoas do cadastro da squad que já entraram no portal (`claimedByUid`), sem a liderança e sem quem já foi designado.
- `POST /api/me/acompanhamento/designados/{squadId}` com `{userId}` (pessoa da squad) **ou** `{email}` (conta do portal de fora da squad, pelo e-mail exato; a pessoa precisa já ter entrado uma vez): grava e avisa a pessoa no sino ("X liberou para você ver as horas... É só para ver"). Repetir não faz nada. Erros 4xx com o motivo: 400 sem pessoa, 403 não lidera a squad, 404 pessoa não encontrada ou inativa, 409 já lidera / limite de 10 / squad sem Jira.
- `DELETE /api/me/acompanhamento/designados/{squadId}/{userId}`: tira o acesso (sem erro se a pessoa não estava na lista). Os dois devolvem a squad atualizada.
- `GET /api/me/acompanhamento/acesso`: `{designated: [{squadId, key, name, grantedByName}]}`, para qualquer pessoa logada: em que squads ela vê o painel por designação. A Home, a busca e a paleta usam isto para mostrar o cartão do Acompanhamento.
- `GET /api/me/acompanhamento` passa a incluir as squads designadas da pessoa, além das que ela lidera. Todas com `Cache-Control: no-store`.

Quem vê por designação enxerga as horas de **todas** as pessoas da squad. A tela avisa isso a quem libera e diz ao designado quem liberou. Se o designado não tiver token do Jira, a leitura usa o da liderança, como sempre.

## Links e onde cada aviso se configura (2026-12-17)

Os avisos de horas, de entregas de dono único, o "Enviar agora" e o aviso de designação levam `/acompanhamento?squadId=<id>` (o consolidado de várias squads segue `/acompanhamento`), e o "Abrir o painel" do Google Chat também. A configuração por pessoa (Minhas squads) e a visão do administrador estão em `docs/avisos-api.md`.
