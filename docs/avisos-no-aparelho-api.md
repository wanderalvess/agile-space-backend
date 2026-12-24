# Avisos no aparelho (Web Push)

Leva ao celular ou computador, com o portal fechado, o que já chegou no sino. Tudo da própria pessoa (JWT).

| Rota | O que faz |
|---|---|
| `GET /api/me/aparelhos` | `{disponivel, chavePublica, aparelhos[]}`. O endereço de entrega nunca volta. |
| `POST /api/me/aparelhos` | `{endpoint, keys: {p256dh, auth}, nome}`. O mesmo navegador passa a ser de quem ligou por último. Até 10 por pessoa (sai o mais antigo). |
| `DELETE /api/me/aparelhos/{id}` | Tira o aparelho. De outra pessoa: 404. |
| `POST /api/me/aparelhos/{id}/teste` | Envia na hora: `{ok, mensagem}`. |
| `PUT /api/me/notificacoes/preferencias/{tipo}/aparelho` | `{ativo}`: o tipo vai ou não ao aparelho. O sino não muda. |

## Regras
- Ponto único: `NotificationService.notifyUsers` chama `PushService.avisar` depois do commit, em fila própria. Aviso que não foi ao sino não vai ao aparelho.
- Padrões e textos em `NotificationCatalog.APARELHO`. **O texto é fixo** porque aparece na tela bloqueada: sem nomes, horas ou títulos. Tipo novo de aviso precisa de uma linha lá (há teste).
- Lembretes pessoais (`AVISO_PESSOAL:`) vão sempre: a pessoa já os ligou.
- 404/410 do serviço de push apaga o aparelho. Conta desativada não recebe.
- Sair da conta ou redefinir a senha apaga todos os aparelhos; ao entrar de novo, o mesmo navegador religa sozinho.
- O servidor só fala com `app.push.allowed-hosts`, por https, sem seguir redirecionamento.

## Ligar numa instalação
1. `node scripts/gerar-chaves-push.js` e pôr as duas linhas no `.env` (a privada é segredo). Uma vez só: trocar as chaves desliga todos.
2. `APP_PUBLIC_URL` (https) ou `PUSH_SUBJECT` preenchido.
3. O portal precisa estar em https e o servidor precisa sair para os hosts de push (porta 443).
4. Log na subida: `[push] avisos no aparelho: ATIVO`.
