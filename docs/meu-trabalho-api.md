# Meu trabalho no Jira

Aba "Meu trabalho" no Meu espaço: as issues em que a própria pessoa lançou horas num período, mais a stack e a observação que ela escreveu em cada uma.

## Endpoints (pessoa logada; cada um só lê e escreve o que é seu)

- `GET /api/me/meu-trabalho?de=AAAA-MM-DD&ate=AAAA-MM-DD`: lê o Jira **na hora** com o token da própria pessoa (`UserJiraConfig`), porque o período pode passar da janela de 10 dias úteis que o Acompanhamento guarda. JQL: `worklogAuthor = currentUser()` com as datas alargadas em um dia; o dia de cada lançamento vem do `started` (fuso de São Paulo). Período de até 366 dias; até 10 páginas de 50 issues (`truncado` avisa quando passa).
- `PUT /api/me/meu-trabalho/{chave}` com `{stack, observacao}`: stack vazia ou `Java`/`Banco`/`Delphi`/`WSH`/`Gestão`; observação de até 500 caracteres. Guarda em `meu_trabalho_nota` (V122), uma linha por pessoa e issue.

## Subtarefa e principal

- As horas costumam ser lançadas na subtarefa (Codificação, Defeito…), e a planilha de controle usa a issue principal. O `GET` pede o campo `parent` ao Jira e devolve `principal` e `principalTitulo` em cada subtarefa.
- Anotação herdada, campo a campo: se a subtarefa não tem stack (ou observação) própria e a principal tem, o item mostra a da principal e `herdadaDe` traz a chave dela. O que a subtarefa tem vale primeiro. Ao gravar pela linha, a anotação fica na própria subtarefa.

## Regras

- **Só as horas da pessoa.** Lançamentos de colegas na mesma issue não entram na soma. A pessoa é reconhecida por `accountId`, `name`, `key` ou e-mail do autor contra a conta do cadastro (`User.jiraAccountId`) e as contas dos vínculos com squads, sem diferenciar maiúsculas e nunca pelo nome de exibição. Sem conta cadastrada: 409.
- Issues com mais de 20 lançamentos têm todos os lançamentos lidos (a busca devolve só os 20 primeiros).
- Itens do mais recente para o mais antigo; `horas` com uma casa decimal; `jiraUrl` só http(s), para o link da issue.
- As horas não são guardadas: sempre vêm do Jira. Só stack e observação ficam no portal, e só a própria pessoa lê.

## Trabalho fora do Jira (MEU-n)

- `POST /api/me/meu-trabalho/manuais` com `{titulo, data, horas, stack, observacao}` cria; `PUT /api/me/meu-trabalho/manuais/{MEU-n}` altera; `DELETE` exclui. Só a própria pessoa; de outra pessoa dá 404.
- Guarda em `meu_trabalho_manual` (V123). O número é sequencial por pessoa (`max + 1`): MEU-1, MEU-2… O Scrum Poker não tem identificador próprio para tarefa sem Jira, por isso a numeração é nova.
- Entra no `GET` do período pela `data`, com `tipo = "Fora do Jira"` e `manual = true`, e soma em `horasTotais`. `PUT /{chave}` (observação de issue) recusa chave `MEU-`.

## Importar de planilha

- `POST /api/me/meu-trabalho/importar/conferir` (multipart, campo `file`, até 5 MB, .xlsx ou .csv): **não grava nada**. Lê a primeira aba (`PlanilhaLeitor`, sem biblioteca; XML sem DTD/entidades externas; limite de 40 MB descompactado e 5000 linhas), acha as colunas pelo cabeçalho (TAREFA/Issue/Chave, Observação, Stack/Tipo 2, Ano, Mês) ou pelo jeito dos valores, e confere os números no Jira em lotes de 40 (`key in (...)`). Quando o Jira recusa o lote por uma chave inexistente, tira as chaves citadas no erro e tenta de novo.
  - "KEY-1 / 2 / 3" vira três issues do mesmo projeto; links do Jira são lidos; número solto depois de texto (ex.: datas) não vira issue.
  - Stack: "API Java" → Java, "PL/SQL"/SQL/Oracle → Banco, Delphi, WSH, Gestão; outra fica vazia e é listada em `stacksNaoReconhecidas`.
  - Devolve `achadas` (com o que já está salvo, para mostrar conflito), `naoAchadas` (motivo, observação, stack e o primeiro dia do mês da linha) e `linhasSemDados`.
- `GET /api/me/meu-trabalho/importar/issue/{chave}`: confere uma issue digitada para vincular uma linha não encontrada (404 se não existe ou a pessoa não tem acesso).
- `POST /api/me/meu-trabalho/importar/aplicar` com `{itens:[{chave,stack,observacao}], manuais:[{titulo,data,stack,observacao}], substituir}`: grava numa transação. O que a pessoa já escreveu vale, a não ser `substituir = true`; valor vazio nunca apaga. Várias linhas da mesma issue têm as observações juntadas. As linhas viradas trabalho fora do Jira ganham MEU-n com 0 h.
- Status e Tipo da planilha não são importados: o Jira continua sendo a fonte.
