# Avisos pessoais: lembrete de horas, itens parados e resumo semanal

Três avisos que cada pessoa liga para si, em Conta › Notificações › Lembretes pessoais. Falam só da própria pessoa (nunca de colegas), chegam no sino e, se ela configurou, no Google Chat pessoal (`UserChatService`). **Nascem desligados**: sem linha em `personal_alert` = sem aviso (V121).

## Endpoints (pessoa logada; cada um só lê e muda os seus)

- `GET /api/me/avisos-pessoais`: os três avisos com os padrões aplicados (`ativo`, `hora`, `diaSemana`, `limiteDias`, `contaJiraCadastrada`, `ultimoEnvioEm`, `ultimoResultado`, `proximoEnvioEm`).
- `PUT /api/me/avisos-pessoais/{tipo}` com `{ativo?, hora?, diaSemana?, limiteDias?}`. Ligar exige conta do Jira vinculada (409 sem ela). Valida `hora` HH:mm, `diaSemana` 1 a 5 (só o resumo) e `limiteDias` 1 a 30 (só os parados). Ligar depois do horário de hoje começa na próxima janela, sem disparar na hora.
- `POST /api/me/avisos-pessoais/{tipo}/teste`: manda agora o aviso de verdade com os dados de hoje (sino + Chat) ou devolve o motivo de não haver nada a avisar. Intervalo mínimo de 10 s por pessoa.

## Tipos e padrões

| Tipo | Padrão | Quando envia |
|---|---|---|
| `LEMBRETE_HORAS` | dia útil 09:30 | o último dia útil não tem nenhuma hora lançada pela pessoa |
| `MEUS_PARADOS` | dia útil 09:30, limite 3 dias | há item não concluído da sprint ativa, no nome da pessoa, com `staleSinceDays` >= limite |
| `RESUMO_SEMANAL` | sexta 16:00 | a pessoa tem itens na sprint ativa: concluídos, em andamento, a fazer, horas da semana, horas restantes e dias úteis que faltam |

Quando não há nada a avisar, nada é enviado (nunca um "tudo certo"); o resultado fica em `ultimoResultado`.

## Regras que evitam aviso errado

- **Lembrete de horas não afirma "0 h" sem leitura boa.** A leitura de horas (`squad_worklog_sync`) precisa ser `OK`, ter sido feita **depois do fim do dia conferido** e a janela cobrir o dia. Senão não envia.
- Folga, ausência cadastrada e feriado da squad no dia conferido não geram aviso (`SquadCalendarService`; o dia é o último dia útil sem feriado, o mesmo do cartão "Horas sem apontamento").
- A pessoa é ligada às suas squads pelo vínculo (`squad_members.claimed_by_uid`) ou pela conta do Jira do cadastro; sem nenhum, o aviso fecha o dia dizendo "Conta do Jira não cadastrada". A regra é a mesma do aviso pessoal de discrepâncias e de Minhas squads (`JiraIdentityService`, ver `docs/avisos-api.md`).
- Itens de colegas nunca entram: só `assignee_id` igual à conta da pessoa.

## Agendador

`PersonalAlertScheduler` confere a cada minuto (`America/Sao_Paulo`). Fica **ligado por padrão** porque cada aviso é opt-in por pessoa; `app.aviso-pessoal.enabled=false` desliga tudo. Um dia só é processado uma vez por aviso (`ultimo_dia_processado`), e o sino é deduplicado por `AVISO_PESSOAL:<tipo>:<data>:<usuário>`.

## Meu Google Chat e Minhas squads

O Meu Google Chat (`/api/me/notificacoes/chat`) recebe os lembretes pessoais e o aviso pessoal de discrepâncias da sprint, e a frase do teste diz isso. Os avisos por squad da pessoa (horas da liderança e discrepâncias) ficam no bloco Minhas squads da mesma tela: `GET /api/me/avisos/squads`, em `docs/avisos-api.md`.
