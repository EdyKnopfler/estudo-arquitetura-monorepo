---
tier: semantic
type: Note
generated:
  by: process:ai-memory/3.7.5
  at: 2026-12-13T23:51:54Z
---
# Como escolher o papel (web vs. sagas) por profile

Cada domínio (`reservas-interno`, `pagamento-interno`, `sessaocompra`) é um artefato único com controller REST e listener de fila no mesmo processo; qual entrypoint fica ativo em cada instância é decidido em runtime por profile Spring.

## Profiles se combinam

`SPRING_PROFILES_ACTIVE` aceita lista separada por vírgula. O projeto usa profile pra domínio (`hotel`/`voo`) e, ortogonalmente, pra papel (`web`/`sagas`), ativados juntos:

```
SPRING_PROFILES_ACTIVE=hotel,web    # instância REST de hotel
SPRING_PROFILES_ACTIVE=hotel,sagas  # instância consumidora de fila de hotel
SPRING_PROFILES_ACTIVE=voo,web
SPRING_PROFILES_ACTIVE=voo,sagas
```

## `@Profile` controla quais beans existem

`@Profile` vai só no **entrypoint** de cada papel: `@Profile("web")` no `@RestController`, `@Profile("sagas")` no listener de fila, `@Profile("timeout")` no job — se o profile não está ativo, o bean **não é instanciado** (não é "existe desligado").

`@Service` e repositórios ficam **sem** `@Profile`: são a regra de negócio compartilhada, a mesma acionada por portas diferentes (REST, fila, job). Ex.: a mesma regra de reservas atende a pré-reserva (`web`) e a confirmação/desfazer da SAGA (`sagas`).

```java
@RestController
@Profile("web")
public class ReservasInternoController { ... }

@Component
@Profile("sagas")
public class ReservasSagas implements NoSaga { ... } // ciclo de vida no RegistradorSagas, importado pela SagasWiring
```

## Pegadinha: propagar o profile pra cadeia de configuração inteira

`@Profile` no componente "visível" não basta se ele depende de `@Configuration`/`@Bean` com efeito colateral na subida (abrir socket, criar pool). Exemplo real deste projeto: `RabbitConfig` (`sagas-common`) declara `Connection`/`Channel` sem `@Profile` — numa instância `web`-only isso abriria conexão com RabbitMQ à toa.

**Decisão tomada:** não anotar `RabbitConfig` diretamente — isso vazaria a convenção de nome de profile (`"sagas"`) pra dentro de uma biblioteca (`sagas-common`) que deveria ser agnóstica a quem a consome. Em vez disso, cada módulo consumidor tem sua própria classe-ponte, só ela carrega o `@Profile`, e usa `@Import` pra trazer as classes da lib:

```java
// com.derso.arquitetura.reservasinterno.sagas.SagasWiring
@Configuration
@Profile("sagas")
@Import({ JacksonConfig.class, RabbitConfig.class, Messaging.class, RegistradorSagas.class })
public class SagasWiring {}
```

Em `pagamento-interno` a ponte é `@Profile({ "web", "sagas", "pendencias" })`: `web` e `pendencias` também precisam de `Messaging`, porque o webhook (e o job que retoma o que ele não conseguiu) publica a primeira mensagem da SAGA na fila `pagamento`. O mecanismo é o mesmo, só a lista de profiles muda; o `RegistradorSagas` (consumo) fica numa ponte interna só com `@Profile("sagas")`.

Funciona porque `@Profile` é um `@Conditional` avaliado pelo `ConfigurationClassParser` **antes** de processar `@Import` — se o profile não bate, a classe inteira (e tudo que ela importaria) é ignorada. `@Import` aceita `@Component` puro além de `@Configuration`, por isso dá pra importar `Messaging` (que é `@Component`) junto com os dois `@Configuration`. Consequência prática: `com.derso.arquitetura.sagas` **não entra** no `@ComponentScan` do app (senão seria varrido incondicionalmente, contornando a gate) — a única porta de entrada pro pacote da lib passa a ser esse `@Import` explícito.

## Desligar o servidor web na instância só-fila

Property, não anotação — em `application-sagas.yaml`:

```yaml
spring:
  main:
    web-application-type: none
```

## Aplicado em cada domínio

`reservas-interno` e `pagamento-interno`: o `@RestController` leva `@Profile("web")`; o nó da SAGA (`NoSaga`) do papel fila leva `@Profile("sagas")`, junto com a cadeia de `@Configuration` da qual depende — via a classe-ponte `SagasWiring` (ver seção acima; em `pagamento-interno` ela também vale pro `web`, que publica). `application-sagas.yaml` seta `spring.main.web-application-type: none`; não foi necessário um `application-web.yaml` em nenhum dos dois domínios (nada específico do papel web além do que já está em `application.yaml`/`application-<domínio>.yaml`).

`sessaocompra` segue o mesmo mecanismo, com um papel a mais: `timeout` — `@Profile("timeout")` no `TimeoutTask` (`@Scheduled`) + `application-timeout.yaml` com `web-application-type: none`. O papel `sagas` dela (pontas da SAGA) segue o padrão acima — ver [purchase-flow-design.md](purchase-flow-design.md).

**Flyway roda só no profile `web`**: `spring.flyway.enabled: false` explícito em `application-sagas.yaml`/`application-timeout.yaml`/`application-pendencias.yaml` dos três domínios. Non-óbvio: Flyway precisa de 2 conexões simultâneas pra coordenação de lock durante a migration — com múltiplas instâncias de um profile não-web tentando migrar ao mesmo tempo (e pool pequeno, como em `sessaocompra-timeout`), elas travam entre si até estourar timeout.

Pagamento não tem eixo de domínio (hotel/voo) — só o eixo de papel, então `SPRING_PROFILES_ACTIVE=web` / `sagas` / `pendencias` direto, sem combinar com nada. `pendencias` é o job do webhook (`@Scheduled`, instância única, `web-application-type: none`), mesmo princípio do `timeout` de `sessaocompra`. A fiação da fila (`sagas.consumers`, com `proximafila: hotel`, `filaanterior: sessaocompra`) fica em `application-sagas.yaml` mesmo, não precisou de arquivo por domínio — `estafila` é exceção, ver [saga-choreography.md](saga-choreography.md#peças).
