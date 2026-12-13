package com.derso.arquitetura.pagamentointerno.sessaocompra;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.derso.arquitetura.webbase.http.ChamadaHttp;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// sessaocompra responde o desfecho do aviso no corpo; aqui ele vira tipo fechado —
// docs/state-handling.md#transição-que-não-pega
@Component
public class SessaoCompraClient {

    public sealed interface AvisoEfetuado {
        // Efetuado agora ou antes: a sessão já sabe
        record Registrado() implements AvisoEfetuado {}
        record SessaoEncerrada(String status) implements AvisoEfetuado {}
        record Ambiguo(RestClientException causa) implements AvisoEfetuado {}
    }

    public sealed interface AvisoRecusado {
        // Recusado agora ou antes
        record Registrado() implements AvisoRecusado {}
        // Sessão já paga ou encerrada: a recusa não se aplica
        record NaoAplicado(String desfecho, String status) implements AvisoRecusado {}
        record Ambiguo(RestClientException causa) implements AvisoRecusado {}
    }

    // Espelha AvisoPagamentoResponse de sessaocompra (módulo separado, sem tipos compartilhados)
    public record AvisoPagamentoResponse(String desfecho, String status) {}

    private final RestClient restClient;

    public SessaoCompraClient(
        @Value("${sessaocompra.url}") String urlServico,
        @Value("${sessaocompra.client-id}") String clientId,
        @Value("${sessaocompra.client-secret}") String clientSecret
    ) {
        this.restClient = RestClient.builder()
            .baseUrl(urlServico)
            .requestFactory(TimeoutHttp.padrao())
            .defaultHeader("X-Client-Id", clientId)
            .defaultHeader("X-Client-Secret", clientSecret)
            .build();
    }

    public AvisoEfetuado pagamentoEfetuado(UUID idSessaoCompra) {
        return traduzirEfetuado(avisar("pagamento-efetuado", idSessaoCompra));
    }

    public AvisoRecusado pagamentoRecusado(UUID idSessaoCompra) {
        return traduzirRecusado(avisar("pagamento-recusado", idSessaoCompra));
    }

    private ChamadaHttp<AvisoPagamentoResponse> avisar(String aviso, UUID idSessaoCompra) {
        return ChamadaHttp.executar(() -> restClient.put()
            .uri("/servico/sessoes/{id}/" + aviso, idSessaoCompra)
            .retrieve()
            .body(AvisoPagamentoResponse.class));
    }

    static AvisoEfetuado traduzirEfetuado(ChamadaHttp<AvisoPagamentoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<AvisoPagamentoResponse>(var corpo) -> switch (corpo.desfecho()) {
                case "EFETUADO", "JA_EFETUADO" -> new AvisoEfetuado.Registrado();
                case "SESSAO_ENCERRADA" -> new AvisoEfetuado.SessaoEncerrada(corpo.status());
                default -> throw new IllegalStateException("Desfecho de pagamento-efetuado não tratado: " + corpo);
            };
            case ChamadaHttp.Recusa<AvisoPagamentoResponse> r -> throw ChamadaHttp.recusaNaoTratada("avisar pagamento efetuado", r);
            case ChamadaHttp.Ambigua<AvisoPagamentoResponse>(var causa) -> new AvisoEfetuado.Ambiguo(causa);
        };
    }

    static AvisoRecusado traduzirRecusado(ChamadaHttp<AvisoPagamentoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<AvisoPagamentoResponse>(var corpo) -> switch (corpo.desfecho()) {
                case "RECUSADO", "JA_RECUSADO" -> new AvisoRecusado.Registrado();
                case "JA_EFETUADO", "SESSAO_ENCERRADA" -> new AvisoRecusado.NaoAplicado(corpo.desfecho(), corpo.status());
                default -> throw new IllegalStateException("Desfecho de pagamento-recusado não tratado: " + corpo);
            };
            case ChamadaHttp.Recusa<AvisoPagamentoResponse> r -> throw ChamadaHttp.recusaNaoTratada("avisar pagamento recusado", r);
            case ChamadaHttp.Ambigua<AvisoPagamentoResponse>(var causa) -> new AvisoRecusado.Ambiguo(causa);
        };
    }

}
