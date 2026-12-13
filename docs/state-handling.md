---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T19:44:21Z
---
# Tratamento de estado no código

Desenho de como os serviços internos conciliam estado — a forma no código da [diretriz de endpoints orientados a estado](state-driven-endpoints.md). Ainda não implementado: pendências em [todo.md](todo.md#refactor-do-tratamento-de-estado).

## Transições: declaradas no enum, guardadas no SQL

- cada status declara de quais vem (ex.: `PAGAMENTO_EFETUADO` ← `EFETUANDO_PAGAMENTO`, `PAGAMENTO_RECUSADO`)
- a query recebe as origens como parâmetro: `UPDATE … WHERE id = :id AND status IN :origens`
  - transição que mexe em outros campos (ex.: escolher hotel/voo, voltar ao pedido, iniciar pagamento) mantém a query própria, com as origens vindas do enum
  - lotes do job de timeout (`FOR UPDATE SKIP LOCKED`) ficam como estão
- por quê: o UPDATE condicional é compare-and-set — a concorrência fica com o banco, sem lock externo; o enum dá a tabela "de X pra Y" num lugar só, testável sem banco
- descartados:
  - `@Version` (optimistic locking do JPA): troca o "0 linhas → relê" por exceção + retentativa, duas idas ao banco, mexe em tudo
  - só um diagrama na doc: cópia do código, desatualiza

## Laço de decisão

- função pura: (linha atual, agora) → próximo passo (ex.: `Entregar`, `Renovar`, `CriarNoGateway`, `Aguardar`)
- laço: executa o passo, relê a linha, pergunta de novo, até um passo que encerra a chamada
  - a resposta do externo não decide sozinha: muda a linha, e a próxima volta decide
  - "0 linhas" no UPDATE sai de graça: outra chamada mudou o estado, a próxima volta decide a partir daí — sem "relê e decide" espalhado
- limite de voltas (ex.: 3) no lugar de flag de controle (ex.: `podeRenovar`); estourou, exceção
- primeiro em `PagamentoService` (criar / renovar / obter URL); `SessaoCompraService.iniciarPagamento` no mesmo formato
- caso novo = uma linha a mais na função
- descartado: State pattern (classe por status) — cerimônia demais pra 3 status

## Resultado de chamada a outro serviço: tipo fechado

- todo cliente HTTP, externo ou interno, traduz a resposta num tipo fechado por operação (`sealed interface` + records)
  - ex.: confirmar reserva → `Confirmada | NaoConfirmavel | Ambigua`; cancelar pagamento → `Cancelada | JaPaga | Ambigua`; criar pagamento (cliente de `pagamento-interno`) → `Pago | EmCriacao | AguardandoPagamento(url, vencimento)`
  - quem chama trata com `switch` exaustivo: variante nova não compila sem tratamento
- definitivo × ambíguo (resposta 4xx × 5xx/timeout): classificação numa função comum em `web-base`; o significado de cada código fica no cliente da operação
- status em string de outro serviço só existe dentro do cliente que traduz
- entrada (webhook): o DTO traduz pra enum local, com `DESCONHECIDO` (`@JsonEnumDefaultValue`) — cai no falha alto
- sem tipo compartilhado entre módulos: cada lado tem sua tradução
- descartado: `Resultado` genérico (`Ok | Rejeitado(código) | Ambiguo`) — devolve a interpretação do código pra quem chama

## Transição que não pega

"0 linhas" no UPDATE condicional — relê:

- já no destino: sucesso (retentativa idempotente)
- estado conhecido: responde o estado / desfecho e loga ([diretriz](state-driven-endpoints.md#como-evoluir))
- estado imprevisto: exceção

Endpoint chamado por outro serviço responde o desfecho no corpo, e o cliente decide:

- ex.: `pagamento-efetuado` → `JA_EFETUADO`, ou `SESSAO_ENCERRADA` + status
- em `pagamento-interno`, intenção de avisar a sessão:
  - já efetuado: conclui
  - sessão encerrada: log de erro e conclui — provisório até o estorno da confirmação tardia ([todo](todo.md))
  - ambíguo: fica pendente, o job retenta
- por quê: 5xx genérico não separa "estado não permite" de falha passageira — o job de pendências retentaria pra sempre

`marcarStatusCancelamento`: só o job de timeout mexe em `CANCELANDO` — 0 linhas é sempre imprevisto (log de erro).
