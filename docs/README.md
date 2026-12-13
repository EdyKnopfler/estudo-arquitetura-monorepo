---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T19:44:38Z
---
# Índice de documentação

Detalhamento por tópico. A [visão geral do projeto](project-overview.md) traz o resumo executivo com links para cá — carregue cada arquivo abaixo sob demanda, conforme o que a tarefa exigir, não é necessário ler tudo de uma vez.

- [project-overview.md](project-overview.md) — o que é o projeto, stack, módulos e decisões arquiteturais em resumo (ponto de entrada)
- [architecture-overview.md](architecture-overview.md) — mapa de componentes, portas, bancos de dados e fluxo de uma compra ponta a ponta
- [saga-choreography.md](saga-choreography.md) — mecânica da coreografia SAGA (filas, mensagem, compensação)
- [dlq-and-reprocessing.md](dlq-and-reprocessing.md) — desenho da DLQ por fila e do reprocessador (o que cai lá, reprocessar só a falha)
- [purchase-flow-design.md](purchase-flow-design.md) — desenho de como `sessaocompra` amarra pré-reservas, pagamento e a SAGA estendida
- [reconciliation.md](reconciliation.md) — critério de reconciliação de estado com os `-externo` (a favor da venda) e divisão de papéis simulador × nosso lado
- [state-driven-endpoints.md](state-driven-endpoints.md) — diretriz dos endpoints que movem o fluxo: intenção em vez de operação, caminho feliz primeiro, caso conhecido tratado, caso imprevisto falha alto
- [state-handling.md](state-handling.md) — tratamento de estado no código: transições no enum com guarda no SQL, laço de decisão, tipo fechado no resultado de chamadas entre serviços
- [module-boundaries.md](module-boundaries.md) — organização interna da regra de negócio (`reservas-interno`/`pagamento-interno`) e alternativa avaliada (hexagonal)
- [deploy-roles-by-profile.md](deploy-roles-by-profile.md) — como o papel de cada instância (ex.: REST, fila, jobs) é escolhido por profile Spring, mecanismo e pegadinhas
- [security-and-auth.md](security-and-auth.md) — JWT, client-id/secret entre serviços, limitações conhecidas
- [web-base-hardening.md](web-base-hardening.md) — decisões de segurança do `web-base`: wiring da `SecurityFilterChain`, validação de JWT (`iss`/`kid`), client-secret, tratamento de erro — o que existe e por quê
- [testing-strategy.md](testing-strategy.md) — níveis de teste (microsserviço, integrado, sistema), regras, e por que não rodamos contra o compose

Conforme o conteúdo de um tópico crescer, prefira quebrar em subarquivos (ex.: `saga-choreography/compensacao.md`) e indexar aqui, em vez de inflar um único arquivo.
