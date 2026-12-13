package com.derso.arquitetura.reservasinterno.sagas;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

// Só o campoid de cada item de sagas.consumers: qual id da mensagem é a reserva daquele nó (voo-ida e
// voo-volta no mesmo processo). Filas e consumo ficam no RegistradorSagas.
@ConfigurationProperties("sagas")
public record ConsumersSaga(List<Consumer> consumers) {

    public record Consumer(String estafila, String campoid) {
    }

    public String campoId(String fila) {
        return consumers.stream()
            .filter(consumer -> consumer.estafila().equals(fila))
            .map(Consumer::campoid)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Fila sem campoid em sagas.consumers: " + fila));
    }

}
