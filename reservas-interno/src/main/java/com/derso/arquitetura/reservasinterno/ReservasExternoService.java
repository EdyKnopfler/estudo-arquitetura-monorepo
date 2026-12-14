package com.derso.arquitetura.reservasinterno;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.derso.arquitetura.reservasinterno.dto.ReservaExternoRequest;
import com.derso.arquitetura.reservasinterno.dto.ReservaExternoResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// Cada operação devolve um tipo fechado; recusa que não está nele falha alto —
// docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
@Service
public class ReservasExternoService {

  public sealed interface Criacao {
    record Criada(UUID idExterno) implements Criacao {}
    record Ambigua(RestClientException causa) implements Criacao {}
  }

  // Não-idempotente (WHERE confirmado=false do lado de lá): 404 = expirada, inexistente ou já
  // confirmada — ver docs/purchase-flow-design.md
  public sealed interface Confirmacao {
    record Confirmada() implements Confirmacao {}
    record NaoConfirmavel() implements Confirmacao {}
    record Ambigua(RestClientException causa) implements Confirmacao {}
  }

  // Reversão da SAGA (volta pra pré-reserva): 404 = lá já não está confirmada
  public sealed interface Desconfirmacao {
    record Desconfirmada() implements Desconfirmacao {}
    record JaNaoConfirmada() implements Desconfirmacao {}
    record Ambigua(RestClientException causa) implements Desconfirmacao {}
  }

  // 404 = inexistente/expirada ou já confirmada (o externo não diz qual)
  public sealed interface Cancelamento {
    record Cancelada() implements Cancelamento {}
    record NaoCancelavel() implements Cancelamento {}
    record Ambigua(RestClientException causa) implements Cancelamento {}
  }

  private final RestClient restClient;

  public ReservasExternoService(
    @Value("${external-backend.url}") String urlServico,
    @Value("${external-backend.client-id}") String clientId,
    @Value("${external-backend.client-secret}") String clientSecret
  ) {
    this.restClient = RestClient.builder()
      .requestFactory(TimeoutHttp.padrao())
      .baseUrl(urlServico)
      .defaultHeader("X-Client-Id", clientId)
      .defaultHeader("X-Client-Secret", clientSecret)
      .build();
  }

  public Criacao criar(UUID idCliente) {
    var chamada = ChamadaHttp.executar(() -> restClient.post()
        .uri("/reservas")
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ReservaExternoRequest(idCliente))
        .retrieve()
        .body(ReservaExternoResponse.class));

    return traduzirCriacao(chamada);
  }

  public Confirmacao confirmar(UUID idExterno) {
    return traduzirConfirmacao(idExterno, put("/reservas/confirmar/{id}", idExterno));
  }

  public Desconfirmacao desconfirmar(UUID idExterno) {
    return traduzirDesconfirmacao(idExterno, put("/reservas/desconfirmar/{id}", idExterno));
  }

  public Cancelamento cancelar(UUID idExterno) {
    var chamada = ChamadaHttp.executar(() -> restClient.delete()
        .uri("/reservas/{id}", idExterno)
        .retrieve()
        .toBodilessEntity());

    return traduzirCancelamento(idExterno, chamada);
  }

  private ChamadaHttp<?> put(String uri, UUID idExterno) {
    return ChamadaHttp.executar(() -> restClient.put()
        .uri(uri, idExterno)
        .retrieve()
        .toBodilessEntity());
  }

  // Traduções package-private: testadas sem HTTP

  static Criacao traduzirCriacao(ChamadaHttp<ReservaExternoResponse> chamada) {
    return switch (chamada) {
      case ChamadaHttp.Resposta<ReservaExternoResponse> r -> new Criacao.Criada(r.corpo().idReserva());
      case ChamadaHttp.Recusa<ReservaExternoResponse> r -> throw ChamadaHttp.recusaNaoTratada("criar reserva", r);
      case ChamadaHttp.Ambigua<ReservaExternoResponse> a -> new Criacao.Ambigua(a.causa());
    };
  }

  static Confirmacao traduzirConfirmacao(UUID idExterno, ChamadaHttp<?> chamada) {
    return switch (chamada) {
      case ChamadaHttp.Resposta<?> r -> new Confirmacao.Confirmada();
      case ChamadaHttp.Recusa<?> r when r.status().isSameCodeAs(HttpStatus.NOT_FOUND) -> new Confirmacao.NaoConfirmavel();
      case ChamadaHttp.Recusa<?> r -> throw ChamadaHttp.recusaNaoTratada("confirmar reserva " + idExterno, r);
      case ChamadaHttp.Ambigua<?> a -> new Confirmacao.Ambigua(a.causa());
    };
  }

  static Desconfirmacao traduzirDesconfirmacao(UUID idExterno, ChamadaHttp<?> chamada) {
    return switch (chamada) {
      case ChamadaHttp.Resposta<?> r -> new Desconfirmacao.Desconfirmada();
      case ChamadaHttp.Recusa<?> r when r.status().isSameCodeAs(HttpStatus.NOT_FOUND) -> new Desconfirmacao.JaNaoConfirmada();
      case ChamadaHttp.Recusa<?> r -> throw ChamadaHttp.recusaNaoTratada("desconfirmar reserva " + idExterno, r);
      case ChamadaHttp.Ambigua<?> a -> new Desconfirmacao.Ambigua(a.causa());
    };
  }

  static Cancelamento traduzirCancelamento(UUID idExterno, ChamadaHttp<?> chamada) {
    return switch (chamada) {
      case ChamadaHttp.Resposta<?> r -> new Cancelamento.Cancelada();
      case ChamadaHttp.Recusa<?> r when r.status().isSameCodeAs(HttpStatus.NOT_FOUND) -> new Cancelamento.NaoCancelavel();
      case ChamadaHttp.Recusa<?> r -> throw ChamadaHttp.recusaNaoTratada("cancelar reserva " + idExterno, r);
      case ChamadaHttp.Ambigua<?> a -> new Cancelamento.Ambigua(a.causa());
    };
  }

}
