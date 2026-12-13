package com.derso.arquitetura.pagamentointerno.entity;

import static com.derso.arquitetura.pagamentointerno.entity.StatusPagamento.*;

import java.util.EnumSet;
import java.util.Set;

// Tabela de transições do pagamento, por operação: de quais status sai, pra qual vai.
// A guarda fica no UPDATE condicional (WHERE status IN origens) — docs/state-handling.md
public enum TransicaoPagamento {

    REGISTRAR_URL(EnumSet.of(CRIANDO), AGUARDANDO_PAGAMENTO),
    TROCAR_CHAVE(EnumSet.of(CRIANDO), CRIANDO),
    OCUPAR_TENTATIVA(EnumSet.of(CRIANDO), CRIANDO),
    LIBERAR_TENTATIVA(EnumSet.of(CRIANDO), CRIANDO),
    RENOVAR_TENTATIVA(EnumSet.of(AGUARDANDO_PAGAMENTO), CRIANDO),
    REGISTRAR_PAGO(EnumSet.of(AGUARDANDO_PAGAMENTO), PAGO),
    REABRIR_APOS_ESTORNO(EnumSet.of(PAGO), CRIANDO);

    private final Set<StatusPagamento> origens;
    private final StatusPagamento destino;

    TransicaoPagamento(Set<StatusPagamento> origens, StatusPagamento destino) {
        this.origens = origens;
        this.destino = destino;
    }

    public Set<StatusPagamento> origens() {
        return EnumSet.copyOf(origens);
    }

    public StatusPagamento destino() {
        return destino;
    }

    public boolean aceita(StatusPagamento status) {
        return origens.contains(status);
    }

}
