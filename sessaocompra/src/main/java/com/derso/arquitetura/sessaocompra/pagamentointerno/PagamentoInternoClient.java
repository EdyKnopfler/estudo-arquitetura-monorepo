package com.derso.arquitetura.sessaocompra.pagamentointerno;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.derso.arquitetura.sessaocompra.pagamentointerno.dto.CriarPagamentoInternoRequest;
import com.derso.arquitetura.sessaocompra.pagamentointerno.dto.PagamentoInternoResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// O status em string de pagamento-interno só existe aqui dentro; status não previsto falha alto —
// docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
@Service
public class PagamentoInternoClient {

    public sealed interface SituacaoPagamento {
        record AguardandoPagamento(String urlPagamento, Instant vencimento) implements SituacaoPagamento {}
        record Pago() implements SituacaoPagamento {}
        // Outra chamada ainda está criando o link
        record EmCriacao() implements SituacaoPagamento {}
        record Recusado(HttpStatusCode status, String corpo) implements SituacaoPagamento {}
        record Ambiguo(RestClientException causa) implements SituacaoPagamento {}
    }

    // StatusPagamento de pagamento-interno (módulo separado, sem tipos compartilhados)
    private static final String STATUS_AGUARDANDO_PAGAMENTO = "AGUARDANDO_PAGAMENTO";
    private static final String STATUS_PAGO = "PAGO";
    private static final String STATUS_CRIANDO = "CRIANDO";

    private final RestClient restClient;

    public PagamentoInternoClient(
        @Value("${pagamento-interno.url}") String urlServico,
        @Value("${pagamento-interno.client-id}") String clientId,
        @Value("${pagamento-interno.client-secret}") String clientSecret
    ) {
        this.restClient = RestClient.builder()
            .requestFactory(TimeoutHttp.padrao())
            .baseUrl(urlServico)
            .defaultHeader("X-Client-Id", clientId)
            .defaultHeader("X-Client-Secret", clientSecret)
            .build();
    }

    public SituacaoPagamento criar(UUID idSessaoCompra, UUID idReservaHotel, UUID idReservaVooIda, UUID idReservaVooVolta) {
        return traduzir(ChamadaHttp.executar(() -> restClient.put()
            .uri("/pagamentos/{idSessaoCompra}", idSessaoCompra)
            .contentType(MediaType.APPLICATION_JSON)
            .body(new CriarPagamentoInternoRequest(idReservaHotel, idReservaVooIda, idReservaVooVolta))
            .retrieve()
            .body(PagamentoInternoResponse.class)));
    }

    static SituacaoPagamento traduzir(ChamadaHttp<PagamentoInternoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<PagamentoInternoResponse>(var corpo) -> switch (corpo.status()) {
                case STATUS_AGUARDANDO_PAGAMENTO -> new SituacaoPagamento.AguardandoPagamento(corpo.urlPagamento(), corpo.vencimento());
                case STATUS_PAGO -> new SituacaoPagamento.Pago();
                case STATUS_CRIANDO -> new SituacaoPagamento.EmCriacao();
                default -> throw new IllegalStateException("Status de pagamento não tratado: " + corpo.status());
            };
            case ChamadaHttp.Recusa<PagamentoInternoResponse> r -> new SituacaoPagamento.Recusado(r.status(), r.corpo());
            case ChamadaHttp.Ambigua<PagamentoInternoResponse>(var causa) -> new SituacaoPagamento.Ambiguo(causa);
        };
    }

}
