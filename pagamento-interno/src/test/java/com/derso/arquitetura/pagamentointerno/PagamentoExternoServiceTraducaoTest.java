package com.derso.arquitetura.pagamentointerno;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Cancelamento;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Consulta;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Criacao;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Estorno;
import com.derso.arquitetura.pagamentointerno.dto.CriarTransacaoResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;

// Tradução de cada resposta do gateway no tipo fechado da operação, sem HTTP — o contrato real
// fica em PagamentoExternoServiceIntegrationTest
class PagamentoExternoServiceTraducaoTest {

    @Test
    void criacaoPendenteComUrlECriada() {
        var criada = assertInstanceOf(Criacao.Criada.class, PagamentoExternoService.traduzirCriacao(resposta("PENDENTE")));
        assertEquals("http://gateway/pagar", criada.urlPagamento());
    }

    @Test
    void criacaoSemUrlEAmbigua() {
        var semUrl = new CriarTransacaoResponse(UUID.randomUUID(), "PENDENTE", null, Instant.now());
        assertInstanceOf(Criacao.Ambigua.class, PagamentoExternoService.traduzirCriacao(new ChamadaHttp.Resposta<>(semUrl)));
    }

    @Test
    void criacaoExpiradaEExpirada() {
        assertInstanceOf(Criacao.Expirada.class, PagamentoExternoService.traduzirCriacao(resposta("EXPIRADO")));
    }

    @Test
    void criacaoComStatusInesperadoFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> PagamentoExternoService.traduzirCriacao(resposta("PAGO")));
    }

    @Test
    void criacaoRecusadaPeloGatewayERecusada() {
        assertInstanceOf(Criacao.Recusada.class, PagamentoExternoService.traduzirCriacao(recusa(HttpStatus.CONFLICT)));
    }

    @Test
    void criacaoSemRespostaEAmbigua() {
        assertInstanceOf(Criacao.Ambigua.class, PagamentoExternoService.traduzirCriacao(ambigua()));
    }

    @Test
    void cancelamentoCanceladoOuExpiradoEEncerrado() {
        assertInstanceOf(Cancelamento.Encerrada.class, PagamentoExternoService.traduzirCancelamento(resposta("CANCELADO")));
        assertInstanceOf(Cancelamento.Encerrada.class, PagamentoExternoService.traduzirCancelamento(resposta("EXPIRADO")));
    }

    @Test
    void cancelamentoComConflitoNaoECancelavel() {
        assertInstanceOf(Cancelamento.NaoCancelavel.class, PagamentoExternoService.traduzirCancelamento(recusa(HttpStatus.CONFLICT)));
    }

    @Test
    void cancelamentoComOutraRecusaFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> PagamentoExternoService.traduzirCancelamento(recusa(HttpStatus.NOT_FOUND)));
    }

    @Test
    void cancelamentoComStatusInesperadoFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> PagamentoExternoService.traduzirCancelamento(resposta("ESTORNADO")));
    }

    @Test
    void consultaPagaENaoPaga() {
        assertInstanceOf(Consulta.Paga.class, PagamentoExternoService.traduzirConsulta(resposta("PAGO")));
        assertEquals("PENDENTE", assertInstanceOf(Consulta.NaoPaga.class, PagamentoExternoService.traduzirConsulta(resposta("PENDENTE"))).status());
    }

    @Test
    void estornoNuncaLanca() {
        assertInstanceOf(Estorno.Estornado.class, PagamentoExternoService.traduzirEstorno(resposta("ESTORNADO")));
        assertInstanceOf(Estorno.NaoEstornado.class, PagamentoExternoService.traduzirEstorno(resposta("PAGO")));
        assertInstanceOf(Estorno.NaoEstornado.class, PagamentoExternoService.traduzirEstorno(recusa(HttpStatus.NOT_FOUND)));
        assertInstanceOf(Estorno.Ambigua.class, PagamentoExternoService.traduzirEstorno(ambigua()));
    }

    private static ChamadaHttp<CriarTransacaoResponse> resposta(String status) {
        return new ChamadaHttp.Resposta<>(new CriarTransacaoResponse(UUID.randomUUID(), status, "http://gateway/pagar", Instant.now()));
    }

    private static ChamadaHttp<CriarTransacaoResponse> recusa(HttpStatus status) {
        return new ChamadaHttp.Recusa<>(status, "");
    }

    private static ChamadaHttp<CriarTransacaoResponse> ambigua() {
        return new ChamadaHttp.Ambigua<>(new ResourceAccessException("Read timed out"));
    }

}
