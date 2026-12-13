package com.derso.arquitetura.sessaocompra.app.dto;

import com.derso.arquitetura.sessaocompra.entity.SessaoCompraStatus;

// Resposta ao aviso de pagamento-interno: o desfecho vai no corpo e quem chama decide —
// docs/state-handling.md#transição-que-não-pega
public record AvisoPagamentoResponse(Desfecho desfecho, SessaoCompraStatus status) {

    public enum Desfecho {
        EFETUADO,
        JA_EFETUADO,
        RECUSADO,
        JA_RECUSADO,
        SESSAO_ENCERRADA
    }

}
