package com.derso.arquitetura.sessaocompra.entity;

import static com.derso.arquitetura.sessaocompra.entity.SessaoCompraStatus.*;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

// Tabela de transições da sessão, por operação: de quais status sai, pra qual vai.
// A guarda fica no UPDATE condicional (WHERE status IN origens) — docs/state-handling.md
public enum TransicaoSessaoCompra {

    ESCOLHER_ITEM(EnumSet.of(INICIADA), INICIADA),
    INICIAR_PAGAMENTO(EnumSet.of(INICIADA), CRIANDO_PAGAMENTO),
    CONFIRMAR_CRIACAO_PAGAMENTO(EnumSet.of(CRIANDO_PAGAMENTO, PAGAMENTO_RECUSADO), EFETUANDO_PAGAMENTO),
    EFETUAR_PAGAMENTO(EnumSet.of(EFETUANDO_PAGAMENTO, PAGAMENTO_RECUSADO), PAGAMENTO_EFETUADO),
    RECUSAR_PAGAMENTO(EnumSet.of(EFETUANDO_PAGAMENTO), PAGAMENTO_RECUSADO),
    RESERVAR_VIAGEM(EnumSet.of(PAGAMENTO_EFETUADO), VIAGEM_RESERVADA),
    VOLTAR_AO_PEDIDO(EnumSet.of(PAGAMENTO_EFETUADO), INICIADA),
    CANCELAR_INICIADA_VENCIDA(EnumSet.of(INICIADA), CANCELANDO),
    CANCELAR_LARGADA(EnumSet.of(CRIANDO_PAGAMENTO, EFETUANDO_PAGAMENTO, PAGAMENTO_RECUSADO), CANCELANDO),
    CONCLUIR_CANCELAMENTO(EnumSet.of(CANCELANDO), CANCELADA),
    FALHAR_CANCELAMENTO(EnumSet.of(CANCELANDO), FALHA_CANCELAMENTO);

    private final Set<SessaoCompraStatus> origens;
    private final SessaoCompraStatus destino;

    TransicaoSessaoCompra(Set<SessaoCompraStatus> origens, SessaoCompraStatus destino) {
        this.origens = origens;
        this.destino = destino;
    }

    public Set<SessaoCompraStatus> origens() {
        return EnumSet.copyOf(origens);
    }

    public SessaoCompraStatus destino() {
        return destino;
    }

    public boolean aceita(SessaoCompraStatus status) {
        return origens.contains(status);
    }

    // Pras queries nativas, que comparam a coluna como texto
    public List<String> origensComoTexto() {
        return origens.stream().map(Enum::name).toList();
    }

}
