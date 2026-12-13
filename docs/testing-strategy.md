---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T18:10:55Z
---
# Estratégia de testes

Três tipos de teste, cada um com o modo que ele exige — nenhum teste roda em dois modos.

## Rodar

- tudo: [`./run-all-tests.sh`](../run-all-tests.sh) — microsserviço, depois integrado, depois sistema, derrubando os containers de teste ao fim de cada fase
  - parâmetros liga/desliga integrado (padrão sim) e sistema (padrão não, pelo tempo) — uso no [README](../README.md#testes)
  - um Maven por módulo: num reactor só, o processo do Maven fica de pé a suíte inteira e a máquina de 8 GB swapa
  - jars antes: integrado e sistema sobem o jar compilado ([por quê](#teste-integrado))
  - nunca duas fases em paralelo: integrado e sistema precisam dos jars, e a RAM não aguenta
- reactor inteiro: `./mvnw package -DskipTests`, depois `./mvnw test` (microsserviço), `-Pintegrado` ou `-Psistema`
- por módulo (`-pl`, como o script): `install` no lugar de `package` — fora do reactor, `web-base` e `sagas-common` (test-jars) têm que estar no repositório local
  - ex.: `./mvnw -pl <módulo> install`, depois `./mvnw -pl <módulo> test -Pintegrado`
- no fim, liberar RAM: comando em [Reuse de containers](#reuse-de-containers)

## Teste de microsserviço

Um serviço isolado, rodando no próprio processo do teste.

- padrão: `@SpringBootTest` + MockMvc — o serviço inteiro (segurança, validação, JPA, Flyway) de verdade
- Postgres e RabbitMQ: Testcontainers, sempre
  - Postgres: `PostgresTestcontainersConfig` do test-jar do `web-base`
  - RabbitMQ: `RabbitMQTestcontainersConfig` do test-jar do `sagas-common`
    - `RabbitConfig` usa o client cru (sem Spring AMQP), sem `@ServiceConnection` — host/porta entram via `DynamicPropertyRegistrar`
    - módulo consumidor declara `spring-boot-testcontainers`/`testcontainers-rabbitmq` no próprio pom (escopo `test` não é transitivo via test-jar)
- outro serviço chamado por HTTP: mockado na fronteira (`@MockitoBean` no client/service que faz a chamada)
- confere efeito, não só resposta: lê o banco com `JdbcTemplate` (SQL cru — pega coluna trocada que o próprio `@Entity` esconderia)

### Reuse de containers

Postgres/RabbitMQ ficam de pé entre execuções (`withReuse(true)`) — rodar uma classe ou método pela IDE conecta em ~1s.

- ligado pelo projeto, não por máquina: env `TESTCONTAINERS_REUSE_ENABLE` no surefire (parent pom) e em `java.test.config` do `.vscode/settings.json`
  - Testcontainers só lê essa chave de env ou `~/.testcontainers.properties` — arquivo no classpath é ignorado de propósito
  - CI: `-Dtestes.reuse=false` volta ao descartável
- `@Bean(destroyMethod = "")` nas configs: com o destroy method inferido (`close`), o Spring para o container no fim do contexto e anula o reuse
- estado persiste entre execuções — por isso a regra de limpeza abaixo é obrigatória
- derrubar (liberar RAM, ou depois de editar migration já aplicada): `docker rm -f $(docker ps -aq --filter label=org.testcontainers.hash)`

## Teste integrado

Serviços reais conversando entre si.

- marcado com `@Tag("integrado")` — fora do `mvn test` padrão (parent pom exclui a tag; profile `integrado` inverte e roda só eles)
- cada serviço sobe como container via `ServicoEmContainer` (test-jar do `web-base`): jar já compilado no host + imagem só com o JRE, numa network do Testcontainers
  - por que não o `Dockerfile` do módulo: ele builda com Maven dentro do Docker usando `RUN --mount` (cache), que exige BuildKit — o cliente Docker do Testcontainers não suporta. E build Maven dentro do Docker é justamente o passo que pesa na RAM
  - consequência: o jar precisa existir antes (`package` ou `install`); sem ele o teste falha dizendo isso. Jar velho = teste contra código velho
  - uma imagem por módulo, nome fixo `arquitetura-teste/<módulo>`, sobrescrita a cada execução: com nome aleatório, builds iguais viravam a mesma imagem com várias tags, a limpeza do fim (por id) falhava e acumulava
- sem reuse: cada classe monta e derruba seus containers

## Teste de sistema

A cadeia inteira da SAGA, com todos os serviços: mesma mecânica do integrado (`ServicoEmContainer`), mas leva minutos — por isso fora da suíte padrão e do `-Pintegrado`.

- marcado com `@Tag("sistema")`; profile `sistema` roda só eles
- vivem em `sessaocompra` (dona das duas pontas da cadeia)

### Serviços em fases

Teste que passa por muitos serviços não sobe todos de uma vez (~11 JVMs na máquina de 8 GB): cada serviço sobe só na fase em que trabalha e cai depois — pico de 3 JVMs, ao custo de tempo. Infra comum em `AmbienteSaga` (`sessaocompra`); comandos no [README](../README.md#testes).

- a mensagem espera o consumidor que ainda não subiu: quem publica já declara a `proximafila` (durável)
  - serviço derrubado sobe de novo noutra fase com o estado intacto no Postgres
- uma instância de produção pode reunir vários nós (ex.: `voo,sagas` consome `voo-ida` e `voo-volta`); no teste, um nó por container, pra validar cada etapa
  - env `SAGAS_CONSUMERS_0_*` substitui a lista do yaml: lista indexada só é lida da fonte de maior prioridade
- cenário pode partir do meio do fluxo: o teste roda as migrations (Flyway) e semeia as linhas antes de o serviço subir — ele valida o mesmo histórico depois
  - timestamp semeado como `now() at time zone 'UTC'`: a sessão JDBC vem com o fuso da JVM
- contar mensagens: `rabbitmqctl list_queues name messages` — prontas + sem ack, então fila vazia = consumidor terminou (`queueDeclarePassive` só conta as prontas)
- ler sem consumir: `basicGet` sem auto-ack + `basicNack` com requeue
- narrativa: o próprio teste conta o que faz e confere (`RoteiroTesteIntegrado`), terminal com cor + `target/roteiro-<cenário>.txt`; log de container não é guardado
  - sem contexto Spring o logback fica em DEBUG: baixado pra WARN
- um `@Test` chamando as etapas em ordem: para na primeira falha, com o ✘ no roteiro

## Regras (valem pra todos os tipos)

- Docker precisa estar no ar; o teste sobe tudo o mais sozinho — ninguém (nem agente) sobe ambiente à mão pra teste
  - qualquer backend: o Testcontainers detecta. Preferência de dev: rootless — sem VM de RAM fixa (a de 2 GB do Docker Desktop derrubou o teste da cadeia) e sem daemon root
- `.env` carregado no ambiente: client-id/secret vêm de lá ([credenciais de dev](security-and-auth.md#credenciais-de-dev)); `run-all-tests.sh` e `java.test.config` já carregam
  - usuário/senha de Postgres e RabbitMQ não: vêm do container do próprio teste (no integrado, repassados ao serviço via `withEnv`)
- sem `contextLoads` — qualquer `@SpringBootTest` do módulo já prova que o contexto sobe
- dado único por teste (UUID, e-mail, CPF aleatórios) e o teste apaga o que criou em `@AfterEach`
  - container é compartilhado entre testes e, com reuse, entre execuções — um teste não pode depender do estado deixado por outro
  - nunca `DELETE`/`TRUNCATE` geral
- sem `@Transactional` na classe de teste: o service entraria na transação do teste, sem commit real, e a leitura via JDBC não veria a linha
- memória: rodar módulo a módulo (`-pl`) numa máquina de 8 GB

## Simulação de falha dos `-externo`

Os simuladores sorteiam falha de propósito (`CHANCE_FALHA`). Teste precisa de desfecho determinístico:

- só com profile `test` ativo no simulador (`SimuladorDeTeste`); fora dele, sempre sorteio
- desfecho só por config do processo: propriedade `simulacao.resultado` (env `SIMULACAO_RESULTADO`)
  - no `pagamento-externo`, o pagar tem a sua (`simulacao.resultado-pagar`): criar e pagar combinam desfechos diferentes no mesmo processo
  - teste de microsserviço: `@TestPropertySource` por classe; outro desfecho vai num `@Nested` com o seu (outro contexto Spring)
  - teste integrado: um container por desfecho, um de cada vez
- sem header por requisição: ele só existia pro modo contra o compose já no ar (descartado, ver abaixo)

## Descartado: rodar testes contra instâncias do compose já no ar

Tentado em 2026-09-26: modo padrão contra o `docker compose` de dev (sem subir container por execução) + Testcontainers opt-in pra CI. Descartado porque:

- todo teste tinha que funcionar nos dois ambientes — configuração dupla pra tudo:
  - databases `*_test` criados à mão (o `databases.sql` só roda na criação do volume)
  - URL de teste em documento `on-profile: test` de 7 YAMLs, com armadilha de precedência entre arquivos de profile
  - vhost próprio no RabbitMQ, pra não cair nas filas dos consumidores `-sagas` de dev
  - instâncias `-test` dos simuladores no compose (as de dev gravam no banco de dev)
- estado persiste entre execuções — limpeza vira requisito crítico em vez de boa prática
- ambiente pesado: JVMs extras + build de imagens esgotaram RAM e swap da máquina de dev
- ganho pequeno: Postgres/RabbitMQ em container sobem em segundos, e o reuse cobre o ciclo rápido de dev sem modo duplo

`docker compose up` segue sendo o jeito de **rodar a aplicação** localmente — só não é ambiente de teste.
