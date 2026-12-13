package com.derso.arquitetura.pagamentointerno.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

class TransicaoPagamentoTest {

    // Pagamento pago só se mexe pelo estorno: renovar ou trocar tentativa apagaria a cobrança
    @Test
    void soOEstornoSaiDePago() {
        assertEquals(List.of(TransicaoPagamento.REABRIR_APOS_ESTORNO), transicoes(t -> t.aceita(StatusPagamento.PAGO)));
    }

    // Só o webhook registra pago
    @Test
    void soRegistrarPagoChegaEmPago() {
        assertEquals(List.of(TransicaoPagamento.REGISTRAR_PAGO), transicoes(t -> t.destino() == StatusPagamento.PAGO));
    }

    private static List<TransicaoPagamento> transicoes(Predicate<TransicaoPagamento> filtro) {
        return Arrays.stream(TransicaoPagamento.values()).filter(filtro).toList();
    }

}
