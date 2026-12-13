# Estudo Arquitetura (Monorepo)

Testando arquitetura para sistema (simplificado) de Agência de Viagens, simulando pagamento, reserva de hoteis e voos em serviços separados.

---

### 📌 **Análise de Arquitetura**
Confira a visão geral do projeto e o resumo das decisões arquiteturais em [docs/project-overview.md](./docs/project-overview.md) e o detalhamento por tópico em [docs/](./docs/README.md).

---

## Como funciona

### Estados de uma sessão de compra

```mermaid
stateDiagram-v2
    [*] --> INICIADA: cria sessão

    INICIADA --> CRIANDO_PAGAMENTO: reservas completas, pagamento solicitado
    CRIANDO_PAGAMENTO --> EFETUANDO_PAGAMENTO: pagamento criado no externo
    CRIANDO_PAGAMENTO --> INICIADA: cancelado pelo usuário
    INICIADA --> CANCELANDO: timeout
    CRIANDO_PAGAMENTO --> CANCELANDO: abandonada (timeout longo)

    EFETUANDO_PAGAMENTO --> PAGAMENTO_EFETUADO: webhook ou reconciliação, pagamento registrado (SAGA dispara)
    EFETUANDO_PAGAMENTO --> INICIADA: cancelado pelo usuário
    EFETUANDO_PAGAMENTO --> PAGAMENTO_RECUSADO: webhook, pagamento recusado
    EFETUANDO_PAGAMENTO --> CANCELANDO: abandonada (timeout longo)

    PAGAMENTO_RECUSADO --> EFETUANDO_PAGAMENTO: avança de novo (mesma URL ou renovada)
    PAGAMENTO_RECUSADO --> PAGAMENTO_EFETUADO: pago direto no gateway (SAGA dispara)
    PAGAMENTO_RECUSADO --> INICIADA: cancelado pelo usuário
    PAGAMENTO_RECUSADO --> CANCELANDO: abandonada (timeout longo)

    PAGAMENTO_EFETUADO --> VIAGEM_RESERVADA: SAGA completa (pagamento + hotel + voo)
    PAGAMENTO_EFETUADO --> INICIADA: SAGA falhou, compensação cancela o que foi fechado

    CANCELANDO --> CANCELADA: pré-reservas efetuadas desfeitas
    CANCELANDO --> FALHA_CANCELAMENTO: erro ao desfazer

    VIAGEM_RESERVADA --> [*]
    CANCELADA --> [*]
    FALHA_CANCELAMENTO --> [*]
```

### SAGA disparada a partir do webhook de pagamento

```mermaid
flowchart TD
  WH[["webhook pagamento"]]
  WH -->|sucesso| PAGC["pagamento (confirmação)"]

  PAGC -->|EXECUTE| HOT[hotel]
  HOT -->|EXECUTE| IDA[voo ida]
  IDA -->|EXECUTE| VOLTA[voo volta]
  VOLTA -->|EXECUTE| SCC["sessão compra (confirmação)"]

  SCC -.->|"DESFACA, se falhar"| VOLTA
  VOLTA -.->|DESFACA| IDA
  IDA -.->|DESFACA| HOT
  HOT -.->|DESFACA| PAGE["pagamento (estorno)"]
  PAGE -.->|DESFACA| SCR["sessão compra (reversão)"]
```

Desenho completo em [docs/purchase-flow-design.md](docs/purchase-flow-design.md); mecânica de fila em [docs/saga-choreography.md](docs/saga-choreography.md).

---

## Rodar localmente

* Copie `.env.example` → `.env` e `.env.clientes.example` → `.env.clientes`, e preencha os segredos vazios — esses arquivos ficam fora do git, cada clone cria os seus
* Copie `databases.sql.example` → `databases.sql` (cria os databases no primeiro `up`) e troque `'informe a senha'` pelo `DB_PASSWORD` do `.env`
* Gere seu próprio par de chaves JWT e preencha `JWT_PUBLIC_KEY`/`JWT_PRIVATE_KEY` — ver [docs/security-and-auth.md](docs/security-and-auth.md#gerar-o-par-de-chaves-local)
* `docker compose up`

---

## DIA HISTÓRICO: amarramos o SAGAS :)

Registro de quando a coreografia rodou ponta a ponta com handlers dummy (falha simulada no fim da cadeia). No código atual os handlers já começaram a ganhar regra de verdade e a saída abaixo não se reproduz — para rodar, faça antes `git checkout eb095f6` (num clone sem `.env` criado: esse commit ainda versionava os arquivos `.env`).

Hoje a cadeia roda de verdade, com regra de negócio, no teste de sistema da compra ponta a ponta — comando em [Testes](#testes).

Para rodar:

```
docker compose up -d --build db broker pagamento-interno-web pagamento-interno-sagas reservas-interno-hotel-sagas reservas-interno-voo-sagas

curl -v -X POST http://localhost:8087/webhook -H "X-Client-Id: pagamentoExternoId" -H "X-Client-Secret: pagamentoExternoSecret" 2>&1 | tail -30

docker compose logs -f
```

Você deverá ver a saída:

```
pagamento-interno-web-1         | [webhook] disparando SAGA rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
pagamento-interno-sagas-1       | [pagamento] confirmando cobrança — rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
reservas-interno-hotel-sagas-1  | [hotel] confirmando reserva — rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
reservas-interno-voo-sagas-1    | [voo] confirmando reserva — rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
reservas-interno-hotel-sagas-1  | [hotel] cancelando reserva — rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
pagamento-interno-sagas-1       | [pagamento] ESTORNANDO pagamento — rastreio=5c144d50-a3c7-4290-8333-981f20f3e6d6
```

---

## Testes

Precisa do Docker no ar e do `.env` (ver [Rodar localmente](#rodar-localmente)) — Postgres e RabbitMQ sobem sozinhos via Testcontainers (nada do `docker compose`). Estratégia e regras em [docs/testing-strategy.md](docs/testing-strategy.md).

```bash
# suíte um módulo por vez — já carrega o .env
./run-all-tests.sh            # microsserviço + integrados (padrão)
./run-all-tests.sh nao        # só microsserviço
./run-all-tests.sh sim sim    # + testes de sistema (cadeia inteira da SAGA, alguns minutos)

# comandos avulsos abaixo: carregue o .env antes, uma vez por terminal
set -a; source .env; set +a

# testes de microsserviço (suíte padrão)
./mvnw test

# um módulo só (-am compila as libs de que ele depende)
./mvnw test -pl sessaocompra -am

# uma classe só
./mvnw test -pl sessaocompra -am -Dtest=SessaoCompraFluxoTest -Dsurefire.failIfNoSpecifiedTests=false

# testes integrados (serviços reais em container) — o package antes é obrigatório: o teste usa o jar compilado
./mvnw package -DskipTests && ./mvnw test -Pintegrado

# testes de sistema: a compra ponta a ponta pela SAGA, etapa por etapa — roteiro em sessaocompra/target/roteiro-caminho-feliz.txt
./mvnw package -DskipTests && ./mvnw test -pl sessaocompra -am -Psistema -Dtest=SagaCaminhoFelizSistemaTest -Dsurefire.failIfNoSpecifiedTests=false

# a reversão pela cadeia inteira (voo-volta falha, pagamento estornado) — roteiro em sessaocompra/target/roteiro-falha-voo-volta.txt
./mvnw package -DskipTests && ./mvnw test -pl sessaocompra -am -Psistema -Dtest=SagaFalhaVooVoltaSistemaTest -Dsurefire.failIfNoSpecifiedTests=false

# Postgres/RabbitMQ dos testes ficam de pé entre execuções (reuse) — pra liberar RAM:
docker rm -f $(docker ps -aq --filter label=org.testcontainers.hash)
```

---

## Módulos e em que pé estão

Pra quem está chegando: cada módulo com as etapas do fluxo em que ele aparece (as caixas dos diagramas acima, mais a pré-reserva e a criação do pagamento, que vêm antes). Papel entre parênteses. Encaixar e conectar tudo **demora** — um pouquinho a cada final de semana e chegamos lá!

* **clientes**
  * [X] cadastro
  * [X] login, emite JWT
* **sessaocompra** — único ponto de contato do front com o backend ("porteiro", [desenho](docs/purchase-flow-design.md#interação-do-usuário))
  * [X] criar sessão (web)
  * [X] escolher/trocar hotel e voos (web)
  * [X] iniciar pagamento (web)
  * [ ] cancelar pagamento (web)
  * [X] confirmar viagem, fim da SAGA (fila)
  * [X] reverter, falha na SAGA (fila)
  * [X] expirar sessão (timeout)
* **reservas-interno** — hotel e voo
  * [X] pré-reserva / troca (web)
  * [X] cancelar pré-reserva, sessão expirada (web)
  * [X] confirmar (sagas)
  * [X] reverter pra pré-reserva, compensação (sagas)
* **reservas-externo** — simula fornecedor _instável_ de hotel/voo
  * [X] criar pré-reserva
  * [X] confirmar
  * [X] desconfirmar (reverter confirmada)
  * [X] cancelar pré-reserva
* **pagamento-interno**
  * [X] criar pagamento (web)
  * [ ] cancelar pagamento (web)
  * [ ] expirar pagamento não confirmado (timeout)
  * [X] webhook (web — atualiza a sessão e dispara a SAGA)
  * [X] retomar o que o webhook não conseguiu (pendencias)
  * [X] confirmar pagamento (sagas — só repassa: a cobrança já aconteceu no gateway)
  * [X] estornar (sagas)
* **pagamento-externo** — simula gateway de pagamento _instável_
  * [X] criar pagamento
  * [X] pagar (simula o usuário na tela do gateway; chama o webhook)
  * [X] consultar situação do pagamento
  * [X] cancelar pagamento pendente
  * [X] estornar
* **web-base** (biblioteca: autenticação, tratamento de erro e timeout HTTP) — [X] pronto
* **sagas-common** (biblioteca: coreografia SAGA sobre RabbitMQ) — [ ] mecânica pronta; falta ordem ack/publish e publisher confirms
