# Meu trabalho no Jira

Aba "Meu trabalho" no Meu espaço: as issues em que a própria pessoa lançou horas num período, mais a stack e a observação que ela escreveu em cada uma.

## Endpoints (pessoa logada; cada um só lê e escreve o que é seu)

- `GET /api/me/meu-trabalho?de=AAAA-MM-DD&ate=AAAA-MM-DD`: lê o Jira **na hora** com o token da própria pessoa (`UserJiraConfig`), porque o período pode passar da janela de 10 dias úteis que o Acompanhamento guarda. JQL: `worklogAuthor = currentUser()` com as datas alargadas em um dia; o dia de cada lançamento vem do `started` (fuso de São Paulo). Período de até 366 dias; até 10 páginas de 50 issues (`truncado` avisa quando passa).
- `PUT /api/me/meu-trabalho/{chave}` com `{stack, observacao}`: stack vazia ou `Java`/`Banco`/`Delphi`; observação de até 500 caracteres. Guarda em `meu_trabalho_nota` (V122), uma linha por pessoa e issue.

## Regras

- **Só as horas da pessoa.** Lançamentos de colegas na mesma issue não entram na soma. A pessoa é reconhecida por `accountId`, `name`, `key` ou e-mail do autor contra a conta do cadastro (`User.jiraAccountId`) e as contas dos vínculos com squads, sem diferenciar maiúsculas e nunca pelo nome de exibição. Sem conta cadastrada: 409.
- Issues com mais de 20 lançamentos têm todos os lançamentos lidos (a busca devolve só os 20 primeiros).
- Itens do mais recente para o mais antigo; `horas` com uma casa decimal; `jiraUrl` só http(s), para o link da issue.
- As horas não são guardadas: sempre vêm do Jira. Só stack e observação ficam no portal, e só a própria pessoa lê.
