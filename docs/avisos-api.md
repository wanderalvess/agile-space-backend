# Avisos: onde cada configuração mora (unificação de 2026-12-17)

Dois lugares, uma regra cada:

- **Da pessoa** → Meu espaço › Notificações. Tipos do sino, lembretes pessoais (`docs/avisos-pessoais-api.md`), Meu Google Chat e o bloco **Minhas squads** (uma linha por squad em que a pessoa tem vínculo: horas da liderança e o aviso pessoal de discrepâncias daquela squad).
- **Da squad** → Squad › Configurações › Avisos. Google Chat da squad, aviso de discrepâncias da squad e designados do Acompanhamento. **Só a liderança daquela squad.**

O administrador tem uma visão **só de leitura** de todas as squads. Ele não configura aviso de squad nenhuma sem ter vínculo de liderança nela.

## `GET /api/me/avisos/squads` (pessoa logada)

Uma linha por squad em que quem chama tem vínculo (`MembershipService.membershipsOf`), na ordem dos vínculos. As squads vêm sempre dos vínculos de quem chama, nunca de um parâmetro. Administrador sem vínculo recebe `squads: []`. `Cache-Control: no-store`.

```json
{
  "squads": [
    {
      "squadId": "DDWMISSI",
      "name": "Squad Missão",
      "key": "DDWMISSI",
      "lidero": true,
      "horasParaLideranca": true,
      "chatDaSquad": false,
      "contaJiraReconhecida": true
    }
  ],
  "horasEnvioAtivo": true,
  "discrepanciasEnvioAtivo": false
}
```

- `key`: projeto do Jira da squad (pode ser `null`).
- `lidero`: o vínculo da pessoa nesta squad tem liderança.
- `horasParaLideranca`: `app.jira-hours-digest.enabled` está ligado **e** a squad tem projeto do Jira.
- `chatDaSquad`: a squad tem webhook do Google Chat. Vem só o booleano, nunca a URL.
- `contaJiraReconhecida`: a conta do Jira da pessoa nesta squad é conhecida (regra abaixo).
- `horasEnvioAtivo` / `discrepanciasEnvioAtivo`: as chaves do servidor `app.jira-hours-digest.enabled` e `app.discrepancias-aviso.enabled`. Com a segunda desligada (padrão), as preferências são gravadas, mas nada é enviado.

## `GET /api/admin/avisos/squads` (só ADMIN)

Todas as squads (`squads`), por nome. Quem não é ADMIN recebe 403 (no filtro de `/api/admin/**` e de novo no controller). É **só leitura**: não existe endpoint de escrita para o administrador. `Cache-Control: no-store`.

```json
{
  "squads": [
    {
      "squadId": "DDWMISSI",
      "name": "Squad Missão",
      "key": "DDWMISSI",
      "chatConfigurado": true,
      "horasDigestAtivo": true,
      "discrepancias": { "ativo": true, "canalChat": true, "canalSino": false, "hora": "08:00", "frequencia": "DIARIA" },
      "liderancas": 2
    }
  ],
  "horasEnvioAtivo": true,
  "discrepanciasEnvioAtivo": false
}
```

- `horasDigestAtivo`: chave de horas ligada **e** a squad tem projeto do Jira.
- `discrepancias`: `null` quando a liderança nunca salvou o aviso da squad.
- `liderancas`: quantas pessoas (com conta no portal) têm linha de liderança em `project_member_roles` com o id ou o projeto da squad. A expansão por tribo ou segmento não entra na conta.

## Regra única de liderança dos avisos da squad

`/api/squads/{squadId}/discrepancias/aviso` (GET, PUT e `POST /testar`) e o escopo `SQUAD` (panorama) de `/api/squads/{squadId}/discrepancias/meu-aviso` exigem **vínculo com liderança nesta squad** (`SquadAccessService.hasLeadershipLink`, a mesma noção de `AcompanhamentoAccess.leadSquadIds`). Não passam:

- o administrador sem esse vínculo (antes ele passava);
- quem lidera outra squad;
- o membro comum.

Todos recebem 403 ("Só a liderança desta squad configura os avisos da squad." / "O panorama da squad é só para a liderança desta squad."). Continua valendo que ligar o Chat sem webhook dá 409.

`/meu-aviso` (GET e PUT, qualquer escopo) exige **vínculo** nesta squad (`hasMembershipLink`, também sem passe de ADMIN): 403 "Você não tem vínculo com esta squad...". O envio agendado segue a mesma regra: quem perdeu o vínculo deixa de receber, e quem perdeu a liderança deixa de receber o panorama. Os destinatários do sino do aviso da squad continuam sendo a liderança da squad (`SquadHoursService.leadershipUserIds`).

## Regra única da conta do Jira da pessoa (`JiraIdentityService`)

Vale para os lembretes pessoais, para o escopo `MEUS` de `/meu-aviso` e para `contaJiraReconhecida`:

1. a linha do time da squad que a pessoa reivindicou (`squad_members.claimed_by_uid`) e que tem `jira_account_id`;
2. senão, `users.jira_account_id`, quando ele bate com uma linha do time daquela squad.

O nome nunca conta. Se nenhuma das duas existir, ligar `MEUS` dá 409 ("Cadastre a sua conta do Jira...") e `contaJiraCadastrada` volta `false`. O envio filtra "meus itens" pela conta **daquela squad**.

## Central de notificações

`GET /api/me/notificacoes/preferencias`: `HORAS` e `DISCREPANCIAS` vêm com `gerenciadoEm: "minhas-squads"`. É uma âncora da própria tela: a interface rola até o bloco Minhas squads. Um `PUT` nesses tipos dá 400 "Este aviso é escolhido por squad, em Minhas squads."

## Links com a squad

Notificações novas que apontam para telas de squad levam a squad no link, para não cair na squad ativa da sessão:

- horas (aviso da squad, entregas de dono único, "Enviar agora") e o aviso de designação: `/acompanhamento?squadId=<id>`;
- o consolidado de várias squads continua `/acompanhamento`;
- discrepâncias (da squad e pessoal): `/squad/metricas?pergunta=discrepancias&squadId=<id>`;
- as mensagens do Google Chat ("Abrir o painel", "Abrir no portal") também levam `squadId`.

O id vai codificado com `URLEncoder` (UTF-8).
