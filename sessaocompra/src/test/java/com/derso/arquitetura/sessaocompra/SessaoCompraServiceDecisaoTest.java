package com.derso.arquitetura.sessaocompra;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.derso.arquitetura.sessaocompra.SessaoCompraService.PassoPagamento;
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

    @ParameterizedTest
    @EnumSource(names = { "PAGAMENTO_EFETUADO", "VIAGEM_RESERVADA", "ERRO", "CANCELANDO", "CANCELADA", "FALHA_CANCELAMENTO" })
    void depoisDoPagamentoOuDoCancelamentoEstaEncerrada(SessaoCompraStatus status) {
        assertEquals(PassoPagamento.ENCERRADA, SessaoCompraService.decidirPagamento(status, true));
    }

}
