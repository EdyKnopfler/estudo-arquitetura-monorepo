package com.derso.arquitetura.sessaocompra.reservasinterno;

import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.derso.arquitetura.sessaocompra.reservasinterno.dto.CriarReservaInternaRequest;
import com.derso.arquitetura.sessaocompra.reservasinterno.dto.ReservaInternaResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// Hotel e voo falam o mesmo contrato; cada subclasse só aponta pra instância. Tipo fechado por operação,
// recusa não prevista falha alto — docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
public abstract class ReservasInternoClient {

    public sealed interface PreReserva {
        record Feita(UUID idReserva) implements PreReserva {}
        record Ambigua(RestClientException causa) implements PreReserva {}
    }

    public sealed interface Cancelamento {
        record Cancelada() implements Cancelamento {}
        record Ambigua(RestClientException causa) implements Cancelamento {}
    }

    private final RestClient restClient;

    protected ReservasInternoClient(String urlServico, String clientId, String clientSecret) {
        this.restClient = RestClient.builder()
            .requestFactory(TimeoutHttp.padrao())
            .baseUrl(urlServico)
            .defaultHeader("X-Client-Id", clientId)
            .defaultHeader("X-Client-Secret", clientSecret)
            .build();
    }

    public PreReserva criar(UUID idCliente) {
        return traduzirPreReserva("criar pré-reserva", ChamadaHttp.executar(() -> restClient.post()
            .uri("/reservas")
            .contentType(MediaType.APPLICATION_JSON)
            .body(new CriarReservaInternaRequest(idCliente))
            .retrieve()
            .body(ReservaInternaResponse.class)));
    }

    public PreReserva trocar(UUID idReservaAntiga, UUID idCliente) {
        return traduzirPreReserva("trocar pré-reserva " + idReservaAntiga, ChamadaHttp.executar(() -> restClient.put()
            .uri("/reservas/{id}/trocar", idReservaAntiga)
            .contentType(MediaType.APPLICATION_JSON)
            .body(new CriarReservaInternaRequest(idCliente))
            .retrieve()
            .body(ReservaInternaResponse.class)));
    }

    public Cancelamento cancelar(UUID idReserva) {
        var chamada = ChamadaHttp.executar(() -> restClient.delete()
            .uri("/reservas/{id}", idReserva)
            .retrieve()
            .toBodilessEntity());

        return switch (chamada) {
            case ChamadaHttp.Resposta<?> r -> new Cancelamento.Cancelada();
            case ChamadaHttp.Recusa<?> r -> throw ChamadaHttp.recusaNaoTratada("cancelar pré-reserva " + idReserva, r);
            case ChamadaHttp.Ambigua<?> a -> new Cancelamento.Ambigua(a.causa());
        };
    }

    static PreReserva traduzirPreReserva(String operacao, ChamadaHttp<ReservaInternaResponse> chamada) {
        return switch (chamada) {
            case ChamadaHttp.Resposta<ReservaInternaResponse>(var corpo) -> new PreReserva.Feita(corpo.id());
            case ChamadaHttp.Recusa<ReservaInternaResponse> r -> throw ChamadaHttp.recusaNaoTratada(operacao, r);
            case ChamadaHttp.Ambigua<ReservaInternaResponse>(var causa) -> new PreReserva.Ambigua(causa);
        };
    }

}
