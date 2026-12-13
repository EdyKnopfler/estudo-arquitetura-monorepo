---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T19:44:23Z
---
# Visão geral do projeto

Monorepo de estudo simulando uma agência de viagens com transação distribuída entre passagens aéreas, hotel e pagamentos. O foco é praticar arquitetura (SAGA por coreografia, multi-módulo Maven, unidades de deploy separadas) — a regra de negócio real de cada domínio ainda está, em boa parte, por implementar. Detalhe por tópico no [índice](README.md).

## Stack

Java 25 (virtual threads), Spring Boot, Maven multi-módulo (8 módulos + parent POM), Postgres (1 database por bounded context) + Flyway, RabbitMQ (cliente Java cru), Docker Compose. Rodar local: `docker-compose up` (usa `.env` na raiz).

## Módulos

`clientes` · `sessaocompra` (roda por papel via profile `web`/`sagas`/`timeout`) · `reservas-{interno,externo}` (cada um roda 2x via profile `hotel`/`voo`; `reservas-interno` roda ainda 2x por papel via profile `web`/`sagas`) · `pagamento-{interno,externo}` (`pagamento-interno` roda 3x por papel via profile `web`/`sagas`/`pendencias`, sem eixo de domínio) · `web-base` e `sagas-common` (bibliotecas transversais). Mapa completo, portas e diagrama de fluxo: [architecture-overview.md](architecture-overview.md).

## Decisões arquiteturais

- **`reservas-interno`, `pagamento-interno` e `sessaocompra` são cada um um artefato único**, com controller REST e listener de fila no mesmo processo — o papel ativo em cada instância é escolhido por profile Spring em runtime (`@Profile("web")`/`@Profile("sagas")`/`@Profile("timeout")`). Isso dá escala independente entre entrypoint REST e entrypoint de fila (N instâncias web, M instâncias fila) sem o custo de coordenar módulos Maven separados por domínio. `sessaocompra` tem ainda o papel `timeout` (job `@Scheduled`). Mecanismo em [deploy-roles-by-profile.md](deploy-roles-by-profile.md), organização interna da regra de negócio em [module-boundaries.md](module-boundaries.md).
- **SAGA por coreografia, não orquestração central.** Cada serviço só conhece a fila anterior/próxima; erro no handler dispara republish automático de compensação (`tipo=DESFACA`) retroativo na cadeia — mecânica em `sagas-common`. Cadeia `pagamento → hotel → voo-ida → voo-volta`, com `sessaocompra` nas duas pontas (confirma a viagem no fim do sucesso, reverte a sessão no fim da compensação) — desenho em [purchase-flow-design.md](purchase-flow-design.md). Detalhe: [saga-choreography.md](saga-choreography.md).
- **Database por bounded context**, compartilhado pelas instâncias `web` e `sagas` do mesmo domínio (são a mesma unidade lógica de negócio, só split por entrypoint/escala).
- **Duas identidades de autenticação**: JWT para cliente final, client-id/secret por par de serviços internos. Detalhe e limitações conhecidas: [security-and-auth.md](security-and-auth.md).
- **Reconciliação a favor da venda.** O estado interno é presumido; a fonte da verdade são os `-externo`. Conflito de status se resolve consultando lá, e se lá o negócio fechou, seguimos daí em vez de cancelar. Simuladores ficam simples; resiliência é do nosso lado. Critério e exemplos: [reconciliation.md](reconciliation.md).
- **Endpoints orientados a estado.** Quem chama manda a intenção ("avançar", "voltar ao pedido"), quem recebe decide a ação pelo estado atual dos dois lados e responde a etapa. Implementa o caminho feliz; caso conhecido é tratado e respondido com o estado, caso imprevisto falha alto e entra depois, um por vez. Diretriz: [state-driven-endpoints.md](state-driven-endpoints.md); forma no código: [state-handling.md](state-handling.md).
- **Chaos engineering nos simuladores `-externo`**: falha e latência aleatórias propositais (`CHANCE_FALHA`), para exercitar os caminhos de compensação da SAGA.

## Pendências

A mecânica de infraestrutura (filas, auth, config) está mais madura que a regra de negócio que deveria carregar. Em que pé está cada módulo: [README.md](../README.md). Lista detalhada: [todo.md](todo.md) (a implementar) e [to-decide.md](to-decide.md) (a decidir).
