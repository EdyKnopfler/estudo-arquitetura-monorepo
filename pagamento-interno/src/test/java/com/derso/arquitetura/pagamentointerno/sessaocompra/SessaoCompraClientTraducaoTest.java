package com.derso.arquitetura.pagamentointerno.sessaocompra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient.AvisoEfetuado;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient.AvisoPagamentoResponse;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient.AvisoRecusado;
import com.derso.arquitetura.webbase.http.ChamadaHttp;

// Tradução do desfecho que sessaocompra responde, sem HTTP
class SessaoCompraClientTraducaoTest {

    @ParameterizedTest
    @ValueSource(strings = { "EFETUADO", "JA_EFETUADO" })
    void efetuadoAgoraOuAntesERegistrado(String desfecho) {
        assertInstanceOf(AvisoEfetuado.Registrado.class, SessaoCompraClient.traduzirEfetuado(resposta(desfecho, "PAGAMENTO_EFETUADO")));
    }

    @Test
    void efetuadoComSessaoEncerradaTrazOStatus() {
        var encerrada = assertInstanceOf(AvisoEfetuado.SessaoEncerrada.class,
            SessaoCompraClient.traduzirEfetuado(resposta("SESSAO_ENCERRADA", "CANCELADA")));
        assertEquals("CANCELADA", encerrada.status());
    }

    @Test
    void desfechoDesconhecidoFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> SessaoCompraClient.traduzirEfetuado(resposta("RECUSADO", "PAGAMENTO_RECUSADO")));
        assertThrows(IllegalStateException.class, () -> SessaoCompraClient.traduzirRecusado(resposta("EFETUADO", "PAGAMENTO_EFETUADO")));
    }

    @Test
    void recusaNaoPrevistaFalhaAlto() {
        assertThrows(IllegalStateException.class,
            () -> SessaoCompraClient.traduzirEfetuado(new ChamadaHttp.Recusa<>(HttpStatus.NOT_FOUND, "")));
    }

    @Test
    void falhaDeRedeEAmbigua() {
        assertInstanceOf(AvisoEfetuado.Ambiguo.class,
            SessaoCompraClient.traduzirEfetuado(new ChamadaHttp.Ambigua<>(new ResourceAccessException("fora"))));
        assertInstanceOf(AvisoRecusado.Ambiguo.class,
            SessaoCompraClient.traduzirRecusado(new ChamadaHttp.Ambigua<>(new ResourceAccessException("fora"))));
    }

    @ParameterizedTest
    @ValueSource(strings = { "RECUSADO", "JA_RECUSADO" })
    void recusadoAgoraOuAntesERegistrado(String desfecho) {
        assertInstanceOf(AvisoRecusado.Registrado.class, SessaoCompraClient.traduzirRecusado(resposta(desfecho, "PAGAMENTO_RECUSADO")));
    }

    @ParameterizedTest
    @ValueSource(strings = { "JA_EFETUADO", "SESSAO_ENCERRADA" })
    void recusaQueNaoSeAplicaTrazODesfecho(String desfecho) {
        var naoAplicado = assertInstanceOf(AvisoRecusado.NaoAplicado.class,
            SessaoCompraClient.traduzirRecusado(resposta(desfecho, "PAGAMENTO_EFETUADO")));
        assertEquals(desfecho, naoAplicado.desfecho());
    }

    private static ChamadaHttp<AvisoPagamentoResponse> resposta(String desfecho, String status) {
        return new ChamadaHttp.Resposta<>(new AvisoPagamentoResponse(desfecho, status));
    }

}
