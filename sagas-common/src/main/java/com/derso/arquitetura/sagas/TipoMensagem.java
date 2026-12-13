package com.derso.arquitetura.sagas;

// No fio o tipo segue número (Messaging.EXECUTE/DESFACA); a tradução é na leitura —
// docs/saga-choreography.md#peças
public enum TipoMensagem {

    EXECUTE,
    DESFACA;

    static TipoMensagem de(Object valor) {
        if (valor instanceof Number numero) {
            double tipo = numero.doubleValue();
            if (tipo == Messaging.EXECUTE) {
                return EXECUTE;
            }
            if (tipo == Messaging.DESFACA) {
                return DESFACA;
            }
        }
        throw new IllegalArgumentException("Tipo de mensagem da SAGA não reconhecido: " + valor);
    }

}
