package com.derso.arquitetura.sessaocompra;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.derso.arquitetura.sessaocompra.SessaoCompraService.PassoPagamento;
import com.derso.arquitetura.sessaocompra.app.dto.AvisoPagamentoResponse.Desfecho;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompraStatus;

// Função de decisão do início do pagamento, sem Spring nem banco — docs/state-handling.md#laço-de-decisão
class SessaoCompraServiceDecisaoTest {

    @Test
    void iniciadaCompletaIniciaOPagamento() {
        assertEquals(PassoPagamento.INICIAR, SessaoCompraService.decidirPagamento(SessaoCompraStatus.INICIADA, true));
    }

    @Test
    void iniciadaSemTodasAsReservasEstaIncompleta() {
        assertEquals(PassoPagamento.INCOMPLETA, SessaoCompraService.decidirPagamento(SessaoCompraStatus.INICIADA, false));
    }

    @ParameterizedTest
    @EnumSource(names = { "CRIANDO_PAGAMENTO", "EFETUANDO_PAGAMENTO", "PAGAMENTO_RECUSADO" })
    void jaIniciadoRepeteOPedidoDePagamento(SessaoCompraStatus status) {
        assertEquals(PassoPagamento.PEDIR_PAGAMENTO, SessaoCompraService.decidirPagamento(status, true));
    }

    @Test
    void pagaRespondeJaPago() {
        assertEquals(PassoPagamento.JA_PAGO, SessaoCompraService.decidirPagamento(SessaoCompraStatus.PAGAMENTO_EFETUADO, true));
    }

    @Test
    void viagemReservadaRespondeAEtapa() {
        assertEquals(PassoPagamento.JA_RESERVADA, SessaoCompraService.decidirPagamento(SessaoCompraStatus.VIAGEM_RESERVADA, true));
    }

    @ParameterizedTest
    @EnumSource(names = { "ERRO", "CANCELANDO", "CANCELADA", "FALHA_CANCELAMENTO" })
    void canceladaOuComErroEstaEncerrada(SessaoCompraStatus status) {
        assertEquals(PassoPagamento.ENCERRADA, SessaoCompraService.decidirPagamento(status, true));
    }

    @ParameterizedTest
    @EnumSource(names = { "CANCELANDO", "CANCELADA", "FALHA_CANCELAMENTO", "ERRO" })
    void avisoDePagamentoComSessaoEncerradaRespondeEncerrada(SessaoCompraStatus status) {
        assertEquals(Desfecho.SESSAO_ENCERRADA, SessaoCompraService.desfechoSemTransicaoDoEfetuado(status));
        assertEquals(Desfecho.SESSAO_ENCERRADA, SessaoCompraService.desfechoSemTransicaoDoRecusado(status));
    }

    @ParameterizedTest
    @EnumSource(names = { "PAGAMENTO_EFETUADO", "VIAGEM_RESERVADA" })
    void avisoDePagamentoComSessaoPagaRespondeJaEfetuado(SessaoCompraStatus status) {
        assertEquals(Desfecho.JA_EFETUADO, SessaoCompraService.desfechoSemTransicaoDoEfetuado(status));
        assertEquals(Desfecho.JA_EFETUADO, SessaoCompraService.desfechoSemTransicaoDoRecusado(status));
    }

    @Test
    void recusaRepetidaRespondeJaRecusado() {
        assertEquals(Desfecho.JA_RECUSADO, SessaoCompraService.desfechoSemTransicaoDoRecusado(SessaoCompraStatus.PAGAMENTO_RECUSADO));
    }

}
