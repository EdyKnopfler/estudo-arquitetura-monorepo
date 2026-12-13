package com.derso.arquitetura.pagamentointerno;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.derso.arquitetura.pagamentointerno.dto.CriarTransacaoRequest;
import com.derso.arquitetura.pagamentointerno.dto.CriarTransacaoResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// Cada operação devolve um tipo fechado; o status em string do gateway só existe aqui dentro.
// Desfecho que não está no tipo falha alto — docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
@Service
public class PagamentoExternoService {

    public sealed interface Criacao {
        record Criada(UUID idTransacao, String urlPagamento, Instant vencimento) implements Criacao {}
        // Chave repetida tarde (depois de falha ambígua): a transação venceu lá antes da URL chegar aqui
        record Expirada() implements Criacao {}
        record Recusada() implements Criacao {}
        record Ambigua(RestClientException causa) implements Criacao {}
    }

    public sealed interface Cancelamento {
        // Cancelada agora, ou já vencida
        record Encerrada() implements Cancelamento {}
        // 409: pela premissa do gateway, só a paga não se cancela
        record NaoCancelavel() implements Cancelamento {}
        record Ambigua(RestClientException causa) implements Cancelamento {}
    }

    public sealed interface Consulta {
        record Paga() implements Consulta {}
        record NaoPaga(String status) implements Consulta {}
        record Ambigua(RestClientException causa) implements Consulta {}
    }

    // Nenhum desfecho lança: exceção no handler da SAGA seguiria a compensação com o cliente cobrado
    public sealed interface Estorno {
        record Estornado() implements Estorno {}
        record NaoEstornado(String detalhe) implements Estorno {}
        record Ambigua(RestClientException causa) implements Estorno {}
    }

    private static final String HEADER_IDEMPOTENCIA = "Idempotency-Key";

    // StatusPagamento de pagamento-externo (módulo separado, sem tipos compartilhados)
    private static final String STATUS_PENDENTE = "PENDENTE";
    private static final String STATUS_PAGO = "PAGO";
    private static final String STATUS_CANCELADO = "CANCELADO";
    private static final String STATUS_EXPIRADO = "EXPIRADO";
    private static final String STATUS_ESTORNADO = "ESTORNADO";

    private final RestClient restClient;

    public PagamentoExternoService(
        @Value("${external-backend.url}") String urlServico,
        @Value("${external-backend.client-id}") String clientId,
        @Value("${external-backend.client-secret}") String clientSecret
    ) {
        // timeout vira falha ambígua, em vez de travar o PUT
        this.restClient = RestClient.builder()
            .baseUrl(urlServico)
            .requestFactory(TimeoutHttp.padrao())
            .defaultHeader("X-Client-Id", clientId)
            .defaultHeader("X-Client-Secret", clientSecret)
            .build();
    }

    public Criacao criar(String metodo, BigDecimal valor, UUID chaveIdempotencia) {
        return traduzirCriacao(ChamadaHttp.executar(() -> restClient.post()
            .uri("/criar")
            .contentType(MediaType.APPLICATION_JSON)
            .header(HEADER_IDEMPOTENCIA, chaveIdempotencia.toString())
            .body(new CriarTransacaoRequest(metodo, valor))
            .retrieve()
            .body(CriarTransacaoResponse.class)));
    }

    // Idempotente no gateway: cancelar de novo devolve a mesma situação
    public Cancelamento cancelar(UUID idTransacao) {
        return traduzirCancelamento(ChamadaHttp.executar(() -> restClient.post()
            .uri("/cancelar/{idTransacao}", idTransacao)
            .retrieve()
            .body(CriarTransacaoResponse.class)));
    }

    public Consulta consultar(UUID idTransacao) {
        return traduzirConsulta(ChamadaHttp.executar(() -> restClient.get()
            .uri("/consultar/{idTransacao}", idTransacao)
            .retrieve()
            .body(CriarTransacaoResponse.class)));
    }

    // Idempotente no gateway: estornar de novo devolve ESTORNADO
    public Estorno estornar(UUID idTransacao) {
        return traduzirEstorno(ChamadaHttp.executar(() -> restClient.post()
            .uri("/estornar/{idTransacao}", idTransacao)
            .retrieve()
            .body(CriarTransacaoResponse.class)));
    }

    // Traduções package-private: testadas sem HTTP

    static Criacao traduzirCriacao(ChamadaHttp<CriarTransacaoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) when STATUS_EXPIRADO.equals(corpo.status()) ->
                new Criacao.Expirada();
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) when STATUS_PENDENTE.equals(corpo.status()) ->
                corpo.urlPagamento() == null || corpo.vencimento() == null
                    // Resposta incompleta: tratada como ambígua — a próxima chamada repete a mesma chave
                    ? new Criacao.Ambigua(new RestClientException("Gateway não devolveu URL e vencimento: " + corpo.idTransacao()))
                    : new Criacao.Criada(corpo.idTransacao(), corpo.urlPagamento(), corpo.vencimento());
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) ->
                throw new IllegalStateException("Status não tratado na criação da transação " + corpo.idTransacao() + ": " + corpo.status());
            case ChamadaHttp.Recusa<CriarTransacaoResponse> r -> new Criacao.Recusada();
            case ChamadaHttp.Ambigua<CriarTransacaoResponse>(var causa) -> new Criacao.Ambigua(causa);
        };
    }

    static Cancelamento traduzirCancelamento(ChamadaHttp<CriarTransacaoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo)
                when STATUS_CANCELADO.equals(corpo.status()) || STATUS_EXPIRADO.equals(corpo.status()) ->
                new Cancelamento.Encerrada();
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) ->
                throw new IllegalStateException("Desfecho do cancelamento não tratado para " + corpo.idTransacao() + ": " + corpo.status());
            case ChamadaHttp.Recusa<CriarTransacaoResponse> r when r.status().isSameCodeAs(HttpStatus.CONFLICT) ->
                new Cancelamento.NaoCancelavel();
            case ChamadaHttp.Recusa<CriarTransacaoResponse> r -> throw ChamadaHttp.recusaNaoTratada("cancelar transação", r);
            case ChamadaHttp.Ambigua<CriarTransacaoResponse>(var causa) -> new Cancelamento.Ambigua(causa);
        };
    }

    static Consulta traduzirConsulta(ChamadaHttp<CriarTransacaoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) when STATUS_PAGO.equals(corpo.status()) -> new Consulta.Paga();
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) -> new Consulta.NaoPaga(corpo.status());
            case ChamadaHttp.Recusa<CriarTransacaoResponse> r -> throw ChamadaHttp.recusaNaoTratada("consultar transação", r);
            case ChamadaHttp.Ambigua<CriarTransacaoResponse>(var causa) -> new Consulta.Ambigua(causa);
        };
    }

    static Estorno traduzirEstorno(ChamadaHttp<CriarTransacaoResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) when STATUS_ESTORNADO.equals(corpo.status()) ->
                new Estorno.Estornado();
            case ChamadaHttp.Resposta<CriarTransacaoResponse>(var corpo) -> new Estorno.NaoEstornado("status " + corpo.status());
            case ChamadaHttp.Recusa<CriarTransacaoResponse> r -> new Estorno.NaoEstornado(r.status() + " " + r.corpo());
            case ChamadaHttp.Ambigua<CriarTransacaoResponse>(var causa) -> new Estorno.Ambigua(causa);
        };
    }

}
