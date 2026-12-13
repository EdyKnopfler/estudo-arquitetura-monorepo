package com.derso.arquitetura.sessaocompra.pagamentointerno;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.sessaocompra.pagamentointerno.PagamentoInternoClient.SituacaoPagamento;
import com.derso.arquitetura.sessaocompra.pagamentointerno.dto.PagamentoInternoResponse;
import com.derso.arquitetura.webbase.http.ChamadaHttp;

// Tradução da resposta de pagamento-interno no tipo fechado, sem HTTP
class PagamentoInternoClientTraducaoTest {

    @Test
    void aguardandoPagamentoTrazUrlEVencimento() {
        var aguardando = assertInstanceOf(SituacaoPagamento.AguardandoPagamento.class,
            PagamentoInternoClient.traduzir(resposta("AGUARDANDO_PAGAMENTO")));
        assertEquals("http://gateway/pagar", aguardando.urlPagamento());
    }

    @Test
    void pagoEPago() {
        assertInstanceOf(SituacaoPagamento.Pago.class, PagamentoInternoClient.traduzir(resposta("PAGO")));
    }

    @Test
    void criandoEEmCriacao() {
        assertInstanceOf(SituacaoPagamento.EmCriacao.class, PagamentoInternoClient.traduzir(resposta("CRIANDO")));
    }

    @Test
    void statusDesconhecidoFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> PagamentoInternoClient.traduzir(resposta("INESPERADO")));
    }

    @Test
    void recusaVaiComStatusECorpo() {
        var recusado = assertInstanceOf(SituacaoPagamento.Recusado.class,
            PagamentoInternoClient.traduzir(new ChamadaHttp.Recusa<>(HttpStatus.CONFLICT, "{\"erro\":\"x\"}")));
        assertEquals(HttpStatus.CONFLICT, recusado.status());
    }

    @Test
    void falhaDeRedeEAmbigua() {
        assertInstanceOf(SituacaoPagamento.Ambiguo.class,
            PagamentoInternoClient.traduzir(new ChamadaHttp.Ambigua<>(new ResourceAccessException("fora"))));
    }

    private static ChamadaHttp<PagamentoInternoResponse> resposta(String status) {
        return new ChamadaHttp.Resposta<>(
            new PagamentoInternoResponse(UUID.randomUUID(), status, "http://gateway/pagar", Instant.now()));
    }

}
