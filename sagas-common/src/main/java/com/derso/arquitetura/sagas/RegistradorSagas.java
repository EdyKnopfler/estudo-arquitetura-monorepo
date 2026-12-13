package com.derso.arquitetura.sagas;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.env.Environment;

// Lê sagas.consumers, consome cada fila e despacha pro nó pelo tipo, com fila e rastreio no MDC.
// Importado pelo papel que consome; o módulo só fornece o NoSaga.
public class RegistradorSagas implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RegistradorSagas.class);

    // Campos a mais no item (ex.: campoid de reservas-interno) ficam pro módulo
    public record Consumer(String estafila, String filaanterior, String proximafila) {
    }

    private final Messaging sagas;
    private final NoSaga no;
    private final List<Consumer> consumers;

    private volatile boolean running = false;

    public RegistradorSagas(Messaging sagas, NoSaga no, Environment environment) {
        this.sagas = sagas;
        this.no = no;
        this.consumers = Binder.get(environment)
            .bind("sagas.consumers", Bindable.listOf(Consumer.class))
            .orElseThrow(() -> new IllegalStateException("Config sem sagas.consumers"));
    }

    @Override
    public void start() {
        try {
            for (Consumer consumer : consumers) {
                iniciar(consumer);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        running = true;
    }

    private void iniciar(Consumer consumer) throws IOException {
        Optional<String> filaAnterior = Optional.ofNullable(consumer.filaanterior());
        Optional<String> proximaFila = Optional.ofNullable(consumer.proximafila());

        sagas.configurarServico(consumer.estafila(), filaAnterior, proximaFila);
        sagas.iniciarConsumo(
            consumer.estafila() + "-consumer",
            consumer.estafila(),
            filaAnterior,
            proximaFila,
            mensagem -> despachar(no, new MensagemSaga(consumer.estafila(), mensagem))
        );
    }

    static ResultadoHandler despachar(NoSaga no, MensagemSaga mensagem) {
        MDC.put("fila", mensagem.fila());
        if (mensagem.rastreio() != null) {
            MDC.put("rastreio", mensagem.rastreio());
        }
        try {
            return switch (mensagem.tipo()) {
                case EXECUTE -> no.executar(mensagem);
                case DESFACA -> no.desfazer(mensagem);
            };
        } catch (RuntimeException e) {
            log.error("Erro não tratado no nó: nack e compensação pra trás", e);
            throw e;
        } finally {
            MDC.remove("fila");
            MDC.remove("rastreio");
        }
    }

    @Override
    public void stop() {
        sagas.pararConsumo();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

}
