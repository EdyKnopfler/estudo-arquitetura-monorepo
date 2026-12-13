package com.derso.arquitetura.reservasinterno.entity;

import static com.derso.arquitetura.reservasinterno.entity.StatusReserva.*;

import java.util.EnumSet;
import java.util.Set;

// Tabela de transições da reserva, por operação: de quais status sai, pra qual vai.
// A guarda fica no UPDATE condicional (WHERE status IN origens) — docs/state-handling.md
public enum TransicaoReserva {

    CONFIRMAR(EnumSet.of(PRE_RESERVADA), RESERVADA),
    REVERTER(EnumSet.of(RESERVADA), PRE_RESERVADA);

    private final Set<StatusReserva> origens;
    private final StatusReserva destino;

    TransicaoReserva(Set<StatusReserva> origens, StatusReserva destino) {
        this.origens = origens;
        this.destino = destino;
    }

    public Set<StatusReserva> origens() {
        return EnumSet.copyOf(origens);
    }

    public StatusReserva destino() {
        return destino;
    }

    public boolean aceita(StatusReserva status) {
        return origens.contains(status);
    }

}
