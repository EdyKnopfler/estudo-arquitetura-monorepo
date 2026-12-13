package com.derso.arquitetura.sessaocompra.entity;

import java.util.UUID;

// O que a sessão pré-reserva, um por coluna — as queries de cada um ficam separadas (JPQL não parametriza coluna)
public enum ItemViagem {

    HOTEL,
    VOO_IDA,
    VOO_VOLTA;

    public UUID reservaEm(SessaoCompra sessao) {
        return switch (this) {
            case HOTEL -> sessao.getIdReservaHotel();
            case VOO_IDA -> sessao.getIdReservaVooIda();
            case VOO_VOLTA -> sessao.getIdReservaVooVolta();
        };
    }

}
