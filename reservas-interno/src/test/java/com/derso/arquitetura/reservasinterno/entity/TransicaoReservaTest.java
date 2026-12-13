package com.derso.arquitetura.reservasinterno.entity;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TransicaoReservaTest {

    // A compensação devolve a reserva exatamente ao estado de antes da confirmação
    @Test
    void reverterDesfazConfirmar() {
        assertTrue(TransicaoReserva.REVERTER.aceita(TransicaoReserva.CONFIRMAR.destino()));
        assertTrue(TransicaoReserva.CONFIRMAR.aceita(TransicaoReserva.REVERTER.destino()));
    }

}
