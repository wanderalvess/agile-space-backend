# Pesquisas e feedbacks (`/api/surveys`, `/api/public/surveys`)

Pesquisa com perguntas livres (nota 1–5, NPS 0–10, sim/não, escolha única, várias, semáforo, emoji, texto) sobre uma
ferramenta, uma entrega, o clima ou um tema livre. Independe do Radar de clima (`health_check_*`).

## Modos de identificação (`identification`)

| Modo | Login para responder | O que o servidor guarda |
|---|---|---|
| `anonymous` | **Não** (`POST /api/public/surveys/{id}/responses`) | Resposta sem autor (`respondent_id` nulo) e só o **dia** do envio. |
| `confidential` | Sim (`POST /api/surveys/{id}/responses`) | Autor guardado; relatório sem nome (nome só para quem criou, quando houver tela). |
| `identified` | Sim | Autor guardado; nome visível no relatório. |

Pesquisa anônima respondida pelo endpoint autenticado é recusada (400), e o inverso pelo público (403): assim a
resposta anônima nunca passa por um caminho que leia a identidade.

## Anti-duplicidade sem login

`survey_receipts` guarda `(pesquisa, SHA-256(pesquisa:token do navegador))`. O recibo **não referencia a resposta** e
**não tem data/hora**, então não há como ligar recibo a resposta. É trava leve: quem limpa o navegador ou troca de
aparelho responde de novo. Resposta inválida não consome o recibo. O limite por IP (`RateLimitFilter`) e o tamanho do
corpo (128 KB, `SurveyRequestSizeFilter`) protegem o endpoint aberto; teto de 5000 respostas por pesquisa.

## Relatório (`GET /api/surveys/{id}/report`)

Sempre agregado: contagem, média (nota), NPS, % de sim, distribuição, respostas por dia e comentários em ordem
embaralhada (a ordem de chegada não vira pista). Abaixo de `min_responses` devolve `hidden: true` e só a contagem.
Quem vê: criador, ADMIN e os e-mails autorizados (`reportViewerEmails`, resolvidos para ids; e-mail que não é do
portal devolve 400). Só criador/ADMIN editam, encerram e apagam. Com respostas, perguntas e modo não mudam (409).

## Limites

30 perguntas, 12 opções por pergunta, título 255, textos 2000, mínimo de respostas 0–1000.
