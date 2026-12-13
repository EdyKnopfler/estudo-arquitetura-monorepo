package com.derso.arquitetura.pagamentointerno;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.derso.arquitetura.pagamentointerno.PagamentoService.Passo;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;

// Função de decisão do laço, sem Spring nem banco — docs/state-handling.md#laço-de-decisão
class PagamentoServiceDecisaoTest {

    private static final Instant AGORA = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void linkComFolgaEEntregue() {
        assertEquals(Passo.ENTREGAR, decidir(StatusPagamento.AGUARDANDO_PAGAMENTO, AGORA.plus(Duration.ofMinutes(10)), null));
    }

    @Test
    void linkPertoDeVencerERenovado() {
        assertEquals(Passo.RENOVAR, decidir(StatusPagamento.AGUARDANDO_PAGAMENTO, AGORA.plus(Duration.ofMinutes(1)), null));
    }

    @Test
    void semTentativaEmVooCriaNoGateway() {
        assertEquals(Passo.CRIAR_NO_GATEWAY, decidir(StatusPagamento.CRIANDO, null, null));
    }

    @Test
    void tentativaEmVooDentroDaJanelaAguarda() {
        assertEquals(Passo.AGUARDAR, decidir(StatusPagamento.CRIANDO, null, AGORA.minusSeconds(1)));
    }

    @Test
    void tentativaForaDaJanelaEDadaComoMortaECriaDeNovo() {
        assertEquals(Passo.CRIAR_NO_GATEWAY, decidir(StatusPagamento.CRIANDO, null, AGORA.minus(Duration.ofMinutes(5))));
    }

    @Test
    void pagoAguardaOWebhookFecharASessao() {
        assertEquals(Passo.AGUARDAR, decidir(StatusPagamento.PAGO, null, null));
    }

    private static Passo decidir(StatusPagamento status, Instant vencimento, Instant tentativaEm) {
        return PagamentoService.decidir(status, vencimento, tentativaEm, AGORA);
    }

}
