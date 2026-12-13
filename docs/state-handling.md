---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T23:19:22Z
---
# Tratamento de estado no código

Desenho de como os serviços internos conciliam estado — a forma no código da [diretriz de endpoints orientados a estado](state-driven-endpoints.md). Em implementação: pendências em [todo.md](todo.md#refactor-do-tratamento-de-estado).

## Transições: declaradas no enum, guardadas no SQL

- uma transição por operação, com origens e destino, num enum por módulo (ex.: [sessão](../sessaocompra/src/main/java/com/derso/arquitetura/sessaocompra/entity/TransicaoSessaoCompra.java)); o UPDATE condicional recebe as origens como parâmetro
- por operação, não "cada status declara de quais vem": o mesmo destino é alcançado por operações com guardas diferentes
  - ex.: em `pagamento-interno`, renovar (só de `AGUARDANDO_PAGAMENTO`) e reabrir após estorno (só de `PAGO`) levam a `CRIANDO` — juntar as origens deixaria a renovação apagar uma linha paga
- por quê: o UPDATE condicional é compare-and-set — a concorrência fica com o banco, sem lock externo; o enum dá a tabela "de X pra Y" num lugar só, testável sem banco
- descartados:
  - `@Version` (optimistic locking do JPA): troca o "0 linhas → relê" por exceção + retentativa, duas idas ao banco, mexe em tudo
  - só um diagrama na doc: cópia do código, desatualiza

## Laço de decisão

- função pura: estado da linha + agora → próximo passo (entregar, aguardar, renovar, criar no gateway); o laço executa, relê a linha e pergunta de novo
  - a resposta do externo não decide sozinha: muda a linha, e a próxima volta decide
  - "0 linhas" no UPDATE sai de graça: outra chamada mudou o estado, a próxima volta decide a partir daí — sem "relê e decide" espalhado
  - caso novo = uma linha a mais na função, testável sem Spring nem banco
- limite de voltas no lugar de flag de controle; estourou, exceção
- não passam pela decisão:
  - link recém-obtido do gateway: entregue mesmo perto de vencer — renovar, se precisar, fica pra próxima chamada
  - tentativa trocada por outra chamada enquanto esta esperava o gateway: falha alto, sem registrar a URL da antiga
- descartado: State pattern (classe por status) — cerimônia demais pra 3 status

## Resultado de chamada a outro serviço: tipo fechado

- todo cliente HTTP, externo ou interno, traduz a resposta num tipo fechado por operação (`sealed interface` + records)
  - ex.: confirmar reserva → `Confirmada | NaoConfirmavel | Ambigua`; cancelar pagamento → `Encerrada | NaoCancelavel | Ambigua`; criar pagamento (cliente de `pagamento-interno`) → `AguardandoPagamento(url, vencimento) | Pago | EmCriacao | Recusado | Ambiguo`
  - quem chama trata com `switch` exaustivo: variante nova não compila sem tratamento
- definitivo × ambíguo (resposta 4xx × 5xx/timeout): classificação comum em [`ChamadaHttp`](../web-base/src/main/java/com/derso/arquitetura/webbase/http/ChamadaHttp.java); o significado de cada código fica no cliente da operação
  - 4xx ou status que o cliente não prevê: falha alto, não vira variante
- status em string de outro serviço só existe dentro do cliente que traduz
- estorno nunca lança: `NaoEstornado` e `Ambigua` vão pra DLQ sem repassar — a compensação não segue com o cliente cobrado
- entrada (webhook): o DTO mantém a string e traduz pra enum local, com `DESCONHECIDO` — cai no falha alto
  - por quê não `@JsonEnumDefaultValue`: perderia o valor recebido na mensagem do erro, e depende de feature do Jackson ligada
- sem tipo compartilhado entre módulos: cada lado tem sua tradução
- descartado: `Resultado` genérico (`Ok | Rejeitado(código) | Ambiguo`) — devolve a interpretação do código pra quem chama

## Transição que não pega

"0 linhas" no UPDATE condicional — relê:

- já no destino: sucesso (retentativa idempotente)
- estado conhecido: responde o estado / desfecho e loga ([diretriz](state-driven-endpoints.md#como-evoluir))
- estado imprevisto: exceção

Endpoint chamado por outro serviço responde o desfecho no corpo, e o cliente decide:

- ex.: `pagamento-efetuado` → `JA_EFETUADO`, ou `SESSAO_ENCERRADA` + status
- recusa com a sessão já paga: `JA_EFETUADO`, sem mexer — o pago ganha ([reconciliação](reconciliation.md))
- sessão inexistente: 404 — antes era 200 sem efeito, escondendo aviso perdido
- em `pagamento-interno`, intenção de avisar a sessão:
  - já efetuado: conclui
  - sessão encerrada: log de erro e conclui — provisório até o estorno da confirmação tardia ([todo](todo.md))
  - ambíguo ou desfecho imprevisto: fica pendente, o job retenta
- por quê: 5xx genérico não separa "estado não permite" de falha passageira — o job de pendências retentaria pra sempre

Conclusão do cancelamento (job de timeout): só o job mexe em `CANCELANDO` — 0 linhas é sempre imprevisto (log de erro).
