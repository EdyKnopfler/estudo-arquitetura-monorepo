---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T23:51:53Z
---
# Coreografia SAGA

Implementação própria sobre o cliente Java cru do RabbitMQ (`com.rabbitmq.client`, não Spring AMQP), centralizada em `sagas-common`. É **coreografia**, não orquestração: cada serviço só conhece a fila anterior e a próxima na cadeia, sem um coordenador central.

## Peças

- `RabbitConfig` (`sagas-common`): abre uma única `Connection`/`Channel` por instância a partir de `sagas.rabbithost/port/user/password`.
  - `Channel` não aceita publicação concorrente: `Messaging.publicar` é `synchronized` — publisher confirms e channels por thread em [todo.md](todo.md#hygiene--housekeeping)
- `Messaging` (`sagas-common`): declara exchanges/filas e implementa o protocolo de consumo/publicação.
- [`NoSaga`](../sagas-common/src/main/java/com/derso/arquitetura/sagas/NoSaga.java): o nó da cadeia, que cada módulo implementa — `executar(mensagem)` e `desfazer(mensagem)` → `ResultadoHandler`; o módulo só carrega a entidade e aplica a regra
  - `MensagemSaga`: envelope tipado — `tipo` como enum (o número continua no fio; a tradução é na leitura), `rastreio`, `uuid(campo)` que lança se faltar, e a fila de onde veio
  - só tipa o envelope: `Map` × DTO do payload segue em aberto ([protocolo](#protocolo-de-mensagem))
- [`RegistradorSagas`](../sagas-common/src/main/java/com/derso/arquitetura/sagas/RegistradorSagas.java): lê `sagas.consumers`, faz o ciclo de vida (`SmartLifecycle`), consome cada fila e despacha pro nó pelo tipo, com fila e rastreio no MDC (padrão de log no `application-sagas.yaml` de cada módulo)
  - por quê: tira de cada módulo a moldura repetida — ciclo de vida, leitura da config e da mensagem, `tipo == EXECUTE ? … : …`
  - `sagas.consumers` é lista em todos os módulos: um processo pode ser vários nós do mesmo domínio (mesmo banco, ex.: `voo-ida` e `voo-volta`); `Messaging` guarda um consumer por fila
  - campo a mais no item fica pro módulo: `campoid` em `reservas-interno` (qual id da mensagem é a reserva daquele nó)
  - exceção: em `pagamento-interno`, `sagas.estafila` fica no `application.yaml` — os papéis `web` (webhook) e `pendencias` (job do webhook) publicam nessa mesma fila pra iniciar a SAGA; o item da lista reaproveita por placeholder
- Cada módulo tem sua própria classe-ponte `SagasWiring` (`@Profile("sagas")` + `@Import`) pra trazer `RabbitConfig`/`Messaging`/`RegistradorSagas` de `sagas-common` sem acoplar o nome do profile à lib — ver [deploy-roles-by-profile.md](deploy-roles-by-profile.md).

## Protocolo de mensagem

- Exchange único `sagas` (tipo `direct`), uma fila por nome lógico (`pagamento`, `hotel`, `voo-ida`, `voo-volta`, `sessaocompra`), roteamento = nome da fila.
- Toda fila é declarada com dead-letter para o exchange `errors_exchange` / routing key `errors` — mensagem rejeitada sem republish cai lá.
  - vai mudar pra DLQ por fila: [dlq-and-reprocessing.md](dlq-and-reprocessing.md)
- Mensagem é um JSON genérico (`Map<String, Object>`) com um campo `tipo`: `1.0` = `EXECUTE` (seguir adiante), `2.0` = `DESFACA` (compensar, seguir para trás). Default é `EXECUTE` se ausente.
  - em aberto: DTO próprio da fila no lugar do `Map` — a favor, não reaproveitar entidade JPA nem DTO de REST (motivos de mudança diferentes); ganha peso com os ids de negócio no [payload](purchase-flow-design.md#payload-da-mensagem-da-saga)
- `basicQos(1)`: cada instância processa uma mensagem por vez (serializa, mas também é teto de throughput).

## Fluxo de sucesso vs. falha (`Messaging.iniciarConsumo`)

O nó (`executar`/`desfazer`) retorna um `ResultadoHandler(RetornoBroker, Encaminhamento)` — dois eixos ortogonais, o handler controla os dois de forma independente:

- `RetornoBroker`: `ACK` ou `NACK_DLQ` (nack sem requeue, cai no dead-letter).
- `Encaminhamento`: `NENHUM`, `PARA_FRENTE` (publica na `filaProximoServico`, `tipo = EXECUTE`) ou `PARA_TRAS` (publica na `filaServicoAnterior`, `tipo = DESFACA`). O framework sobrescreve o campo `tipo` da mensagem de acordo — o handler não precisa mexer nele, só decidir a direção.

1. Decodifica a mensagem e despacha pro nó (via `RegistradorSagas`).
2. **Handler retorna normalmente** → aplica o `RetornoBroker` e o `Encaminhamento` do `ResultadoHandler` (se a fila de destino não existir — ex. fim da cadeia — simplesmente não publica nada).
3. **Handler lança exceção não capturada** (bug/falha sistêmica, não um `ResultadoHandler` de negócio) → sempre `basicNack` (dead-letter) **e**, se existir fila anterior, republica a mesma mensagem com `tipo = DESFACA` nela — disparando a compensação retroativa automaticamente, sem código extra no handler. Esse caminho não passa pelo `ResultadoHandler` — é a rede de segurança pra erro inesperado, não pra desfecho de negócio previsto.

O handler de negócio expressa os casos esperados (sucesso, falha de negócio, falha em obter resposta do externo) via `ResultadoHandler`; só precisa lançar exceção pro caso realmente inesperado — não precisa saber que está numa saga pra disparar rollback distribuído.

## Cadeia

```
pagamento → hotel → voo-ida → voo-volta → sessaocompra
```

- voo em dois nós, um por perna: cada reserva ganha do framework o sucesso, a falha e a compensação, em vez de lógica própria no handler pra "uma confirmou, a outra não"
  - mesmo processo (`voo,sagas`) consumindo as duas filas — um processo por perna custaria outra JVM

Fiação em `sagas.consumers` de [application-sagas.yaml](../pagamento-interno/src/main/resources/application-sagas.yaml) (`pagamento-interno`), [application-sagas.yaml](../sessaocompra/src/main/resources/application-sagas.yaml) (`sessaocompra`) e [application-hotel.yaml](../reservas-interno/src/main/resources/application-hotel.yaml)/[application-voo.yaml](../reservas-interno/src/main/resources/application-voo.yaml) (`reservas-interno`).

**Quem publica não precisa ser nó da cadeia.** Publicar é só ser cliente da fila; o papel `sagas` é quem fica pendurado nela escutando.

- o início da SAGA é o webhook de pagamento (papel `web` de `pagamento-interno`): publica o `EXECUTE` inicial na fila `pagamento`
- `pagamento` é o primeiro nó da cadeia
  - no sucesso só repassa (a cobrança já aconteceu) — por ora fica: sem código, e aparece no rastreio; alternativa: o webhook publicar direto em `hotel`, com `pagamento` só como fila anterior
  - nada o antecede no caminho de execução: a `filaanterior` dele (`sessaocompra`) só serve à reversão (estorno → `sessaocompra`, ver extensão abaixo)
- `sessaocompra` é a ponta final nas duas direções: sem `filaanterior` nem `proximafila`
  - com anterior, uma exceção no `DESFACA` republicaria `DESFACA` pra trás e a reversão entraria em loop

## Extensão — sessaocompra como bookend do anel

Dois nós (`confirma` depois de `voo-volta`, `reverte` antes de `pagamento`) fazem `sessaocompra` participar do mesmo anel de coreografia, reaproveitando este mecanismo em vez de um consumo de fila à parte. Detalhe em [purchase-flow-design.md](purchase-flow-design.md#saga-estendida--sessaocompra-como-bookend-do-anel), diagrama no [README](../README.md#saga-disparada-a-partir-do-webhook-de-pagamento).
