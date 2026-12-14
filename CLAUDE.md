# Estudo Arquitetura — Agência de Viagens (Monorepo)

Visão geral do projeto (o que é, stack, módulos, decisões arquiteturais):
@docs/project-overview.md

Documentação detalhada em [docs/](docs/README.md), indexada por tópico — carregue sob demanda. Opcionalmente gerida pelo ai-memory: com ele no ar, a fonte viva é a wiki dele e `docs/` é a cópia versionada (fluxo em Escrita).

## Foco (prioridade sobre o resto deste arquivo)

Não quero me limitar com excesso de regras: a doc serve pra eu saber o estado do projeto, o que já decidi, o que falta decidir. Posso mudar de ideia quantas vezes quiser, mas cada mudança deixa a doc coerente pra ser lida depois. Princípios gerais: não repetir informação; perguntar uma coisa de cada vez, sem bombardear; quando tiver que me contrariar ou questionar, comece resumindo e não assuma que algum lado está certo por padrão. Qualquer um deles cede a um motivo forte — é contexto e bom senso.

O controle é meu: eu decido escopo, regras e exceções. A doc é a regra geral; instrução no chat vale pro momento, a menos que eu peça pra atualizar a doc.

- Faça só o que foi pedido. Discutir não é executar: espere meu sinal, e ofereça ("posso fazer X").
- Ponto de conflito: pare e sinalize em uma linha, sem desenvolver — eu decido na hora:
  - "isso contraria a doc em X"
  - "a doc se contradiz em X" (pode ser exceção minha; só o que toca a tarefa)
  - "pedido aberto; leituras possíveis: …"
  - "impedimento: X"
  - "pendência fora do escopo: X" (no fim)
  - "preciso esclarecer N itens" (ver Ritmo da conversa)
- `docs/todo.md` e `docs/to-decide.md`: só leia quando eu mandar.
- Respostas curtas.

### Ritmo da conversa

Não despeje análise: eu penso um item por vez e dirijo o assunto.

- Várias coisas pra tratar: primeiro só a lista resumida, sem desenvolver.
- Depois, um item por mensagem: pergunte e espere. O item corrente só sai quando eu resolver.
- Desdobramento que surgir: uma linha, vai pro fim da fila — não discuta junto.
- Impedimento: sinalize; repriorizar é decisão minha.
- Fim de cada mensagem: até 2 linhas com os itens restantes.

## Escrita (código e docs)

Princípio: cada fato tem um dono, onde mora o detalhe; quem é dono depende do tipo de fato. Fora do dono, no máximo um resumo bem curto, sempre com link pro dono (como citação) — cópia de detalhe desatualiza.

| Tipo de fato | Dono |
|---|---|
| *Como* funciona (já implementado) | o código |
| *Porquê* e o não óbvio: decisão, armadilha | doc de tópico em `docs/` |
| Desenho ainda não implementado | doc de tópico, em detalhe completo (única fonte até virar código) |
| O que falta, em nível de fluxo/feature | `docs/todo.md` |
| O que falta, em nível de implementação | `TODO` no código |
| Decisão em aberto | `docs/to-decide.md` |
| Landing page: em que pé está cada módulo, pra quem chega | `README.md` — visão de negócio, sem detalhe técnico; pode repetir o que a doc diz |

- Ao implementar, a doc encolhe pro porquê e pro não óbvio — pode resumir código quando isso explica algo.
- Estado e "próximos passos" só em `docs/todo.md`, `TODO` no código e `README.md`.
- Doc descreve medidas e decisões, não quem implementa: nome de classe/método/arquivo só quando necessário, e então como link pro código.
- Enumeração que é só exemplo leva "ex.:" — sem isso, a lista se lê como completa.
- Comentário no código só pro que a leitura não mostra, em uma linha; se o porquê está em `docs/`, aponte pra lá.
- `todo.md` e `to-decide.md` são índices: itens curtos que linkam pra doc do tópico quando ela existe — lá mora o detalhe, decidido ou em aberto.
- Só vira decisão o que eu confirmei; o resto tem que constar no `to-decide.md`.

Dois modos de gerir a doc:
- Sem ai-memory: o agente gere `docs/` pelo procedimento abaixo.
- Com ai-memory no ar: ele gere a wiki sozinho a partir da conversa — ninguém edita à mão; pedido explícito de doc vai pelas ferramentas dele. No fim da sessão: compilação da sessão pelo agente, via ai-memory (opcional), e [`.claude/scripts/puxar-wiki.sh`](.claude/scripts/puxar-wiki.sh), que traz pra `docs/` só as páginas (o interno dele — índice, `_meta`, logs, sessões — fica fora).

A doc é autocontida, não depende do ai-memory. O específico do projeto mora só aqui (o ai-memory lê da doc); o que vale entre projetos (ex.: regras de comunicação) também vai pro `profile` dele — repetir lá não conta como duplicação.

Atualizar docs (fim de tarefa com código, ou decisão tomada em conversa) — aqui ler `todo.md`/`to-decide.md` está autorizado:
1. Ache tudo que o assunto toca: `docs/`, `README.md`, `CLAUDE.md`, comentários que citam docs.
2. Proponha o plano por arquivo (muda/sai/entra), separando decidido × em aberto; espere meu sinal.
3. Aplique: marque no `todo.md` o que a tarefa concluiu, tire do `to-decide.md` o que foi decidido.
4. Confira só o que o diff tocou.

Forma: frases curtas e bullets aninhados em vez de parágrafo denso.

## Refactor

- refactor é refactor; mudança de comportamento vai à parte, em commit próprio
- testes integrados e de sistema continuam passando sem alteração
- testes unitários ou de partes menores podem ser adaptados à forma nova, sem mudar o que conferem
- teste que mudaria de significado: pare e sinalize em uma linha ("muda o comportamento X: antes…, agora…")

## Testes

Estratégia e regras obrigatórias em [docs/testing-strategy.md](docs/testing-strategy.md): teste de microsserviço usa sempre Testcontainers (`./mvnw test`); teste integrado entre serviços é `@Tag("integrado")` (`./mvnw package -DskipTests && ./mvnw test -Pintegrado`); teste de sistema (cadeia inteira da SAGA, minutos) é `@Tag("sistema")` (`-Psistema`), fora da suíte padrão. Nenhum teste depende do compose de dev — precisa do Docker no ar e do `.env` carregado. Rodar módulo a módulo (`-pl`): máquina de 8 GB — suíte inteira: `./run-all-tests.sh`.
