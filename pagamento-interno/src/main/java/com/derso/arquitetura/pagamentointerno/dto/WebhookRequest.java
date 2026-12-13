package com.derso.arquitetura.pagamentointerno.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;

// Espelha WebhookRequestDTO de pagamento-externo (módulo separado, sem tipos compartilhados).
// O status em string só existe aqui; o serviço decide pelo enum — docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
public record WebhookRequest(
    @NotNull UUID idTransacao,
    @NotNull String status
) {

    public enum Situacao { PAGO, RECUSADO, DESCONHECIDO }

    public Situacao situacao() {
        return switch (status) {
            case "PAGO" -> Situacao.PAGO;
            case "RECUSADO" -> Situacao.RECUSADO;
            default -> Situacao.DESCONHECIDO;
        };
    }

}
