package com.derso.arquitetura.reservasinterno.sagas;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.derso.arquitetura.reservasinterno.ReservasExternoService;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Confirmacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Desconfirmacao;
import com.derso.arquitetura.reservasinterno.ReservasRepository;
import com.derso.arquitetura.reservasinterno.entity.Reserva;
import com.derso.arquitetura.reservasinterno.entity.TransicaoReserva;
import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.Messaging;
import com.derso.arquitetura.sagas.ResultadoHandler;

import jakarta.persistence.EntityNotFoundException;

@Component
@Profile("sagas")
public class ReservasSagas implements SmartLifecycle {

    private final ConsumersSaga consumersSaga;
    private final Messaging sagas;
    private final ReservasExternoService servicoExterno;
    private final ReservasRepository repositorio;

    private boolean running = false;

    public ReservasSagas(ConsumersSaga consumersSaga, Messaging sagas, ReservasExternoService servicoExterno, ReservasRepository repositorio) {
        this.consumersSaga = consumersSaga;
        this.sagas = sagas;
        this.servicoExterno = servicoExterno;
        this.repositorio = repositorio;
    }

    @Override
    public void start() {
        try {
            for (ConsumersSaga.Consumer consumer : consumersSaga.consumers()) {
                iniciarConsumer(consumer);
            }
            running = true;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void iniciarConsumer(ConsumersSaga.Consumer consumer) throws IOException {
        Optional<String> optFilaAnterior = Optional.ofNullable(consumer.filaanterior());
        Optional<String> optProximaFila = Optional.ofNullable(consumer.proximafila());

        sagas.configurarServico(consumer.estafila(), optFilaAnterior, optProximaFila);

        sagas.iniciarConsumo(
            consumer.estafila() + "-consumer",
            consumer.estafila(),
            optFilaAnterior,
            optProximaFila,
            mensagem -> {
                double tipo = ((Number) mensagem.getOrDefault("tipo", Messaging.EXECUTE)).doubleValue();
                Object rastreio = mensagem.get("rastreio");
                UUID idReserva = idReservaDaMensagem(mensagem, consumer.campoid());

                // findById local (mesmo processo/banco do papel web deste domínio) — não é chamada de
                // rede, é só a PK indexada. idExterno nunca sai daqui pra fora. Ver docs/purchase-flow-design.md.
                Reserva reserva = repositorio.findById(idReserva)
                    .orElseThrow(() -> new EntityNotFoundException("Reserva não encontrada: " + idReserva));

                return (tipo == Messaging.EXECUTE)
                        ? confirmar(reserva, consumer.estafila(), rastreio)
                        : reverter(reserva, consumer.estafila(), rastreio);
            }
        );
    }

    // package-private (não private) pra dar pra testar direto, sem passar pela mensagem/repositório.
    ResultadoHandler confirmar(Reserva reserva, String fila, Object rastreio) {
        return switch (servicoExterno.confirmar(reserva.getIdExterno())) {
            case Confirmacao.Confirmada c -> {
                System.out.println("[" + fila + "] confirmado — rastreio=" + rastreio);
                repositorio.transicionar(reserva.getId(), TransicaoReserva.CONFIRMAR);
                yield ResultadoHandler.ack(Encaminhamento.PARA_FRENTE);
            }
            // Falha de negócio: guarda WHERE confirmado=false do reservas-externo rejeitou — reserva não existe
            // mais/expirou/já foi confirmada. Resposta definitiva, não é ambíguo. Ver docs/purchase-flow-design.md.
            case Confirmacao.NaoConfirmavel n -> {
                System.out.println("[" + fila + "] falha de negócio ao confirmar — rastreio=" + rastreio);
                // TODO status de falha ainda sem nome — docs/todo.md
                yield ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
            }
            // Timeout/infra/5xx: não dá pra saber se o confirmar aconteceu do outro lado. Ambíguo até existir
            // o endpoint `consultar` + a task de retentativa (ver docs/todo.md); por ora só ack e não avança
            // em nenhuma direção — mensagem fica "perdida" até esse trabalho existir.
            case Confirmacao.Ambigua a -> {
                System.err.println("[" + fila + "] falha geral ao confirmar — rastreio=" + rastreio + " — " + a.causa().getMessage());
                yield ResultadoHandler.ack(Encaminhamento.NENHUM);
            }
        };
    }

    // package-private, mesmo motivo de confirmar() acima.
    // Quem recebe DESFACA confirmou antes e não foi quem falhou: volta pra pré-reserva. A compensação
    // segue pra trás em qualquer desfecho daqui.
    ResultadoHandler reverter(Reserva reserva, String fila, Object rastreio) {
        switch (servicoExterno.desconfirmar(reserva.getIdExterno())) {
            case Desconfirmacao.Desconfirmada d -> {
                System.out.println("[" + fila + "] revertido pra pré-reserva — rastreio=" + rastreio);
                repositorio.transicionar(reserva.getId(), TransicaoReserva.REVERTER);
            }
            // Lá já não está confirmada (ex.: DESFACA repetido) — o externo é a fonte da verdade
            case Desconfirmacao.JaNaoConfirmada j -> {
                System.out.println("[" + fila + "] já não estava confirmada no externo — rastreio=" + rastreio);
                repositorio.transicionar(reserva.getId(), TransicaoReserva.REVERTER);
            }
            // TODO falha ambígua: confirmada não tem TTL lá, pode ficar presa — robustez em docs/todo.md
            case Desconfirmacao.Ambigua a ->
                System.err.println("[" + fila + "] falha ao reverter, seguindo — rastreio=" + rastreio + " — " + a.causa().getMessage());
        }

        return ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
    }

    // Id ausente ou inválido lança: o Messaging trata como erro não capturado (nack + DESFACA pra trás)
    static UUID idReservaDaMensagem(Map<String, Object> mensagem, String campoId) {
        Object valor = mensagem.get(campoId);
        if (valor == null) {
            throw new IllegalArgumentException("Mensagem da SAGA sem " + campoId);
        }
        return UUID.fromString(valor.toString());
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
