package com.derso.arquitetura.sagas;

import java.util.Map;
import java.util.UUID;

// Envelope tipado da mensagem que chegou na fila; o payload segue Map — docs/saga-choreography.md#protocolo-de-mensagem
public record MensagemSaga(String fila, Map<String, Object> campos) {

    public TipoMensagem tipo() {
        return TipoMensagem.de(campos.get("tipo"));
    }

    public String rastreio() {
        Object rastreio = campos.get("rastreio");
        return rastreio == null ? null : rastreio.toString();
    }

    // Ausente ou inválido lança: o Messaging trata como erro não capturado (nack + DESFACA pra trás)
    public UUID uuid(String campo) {
        Object valor = campos.get(campo);
        if (valor == null) {
            throw new IllegalArgumentException("Mensagem da SAGA sem " + campo);
        }
        return UUID.fromString(valor.toString());
    }

}
