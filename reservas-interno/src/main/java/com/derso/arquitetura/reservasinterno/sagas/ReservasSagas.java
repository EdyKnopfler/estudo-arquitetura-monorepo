package com.derso.arquitetura.reservasinterno.sagas;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.derso.arquitetura.reservasinterno.ReservasExternoService;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Confirmacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Desconfirmacao;
import com.derso.arquitetura.reservasinterno.ReservasRepository;
import com.derso.arquitetura.reservasinterno.entity.Reserva;
import com.derso.arquitetura.reservasinterno.entity.TransicaoReserva;
import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.MensagemSaga;
import com.derso.arquitetura.sagas.NoSaga;
import com.derso.arquitetura.sagas.ResultadoHandler;

import jakarta.persistence.EntityNotFoundException;

@Component
@Profile("sagas")
public class ReservasSagas implements NoSaga {

    private static final Logger log = LoggerFactory.getLogger(ReservasSagas.class);

    private final ConsumersSaga consumersSaga;
    private final ReservasExternoService servicoExterno;
    private final ReservasRepository repositorio;

    public ReservasSagas(ConsumersSaga consumersSaga, ReservasExternoService servicoExterno, ReservasRepository repositorio) {
        this.consumersSaga = consumersSaga;
        this.servicoExterno = servicoExterno;
        this.repositorio = repositorio;
    }

    @Override
    public ResultadoHandler executar(MensagemSaga mensagem) {
        return confirmar(reserva(mensagem));
    }

    @Override
    public ResultadoHandler desfazer(MensagemSaga mensagem) {
        return reverter(reserva(mensagem));
    }

    // findById local (mesmo processo/banco do papel web deste domínio) — não é chamada de
    // rede, é só a PK indexada. idExterno nunca sai daqui pra fora. Ver docs/purchase-flow-design.md.
    private Reserva reserva(MensagemSaga mensagem) {
        UUID idReserva = mensagem.uuid(consumersSaga.campoId(mensagem.fila()));
        return repositorio.findById(idReserva)
            .orElseThrow(() -> new EntityNotFoundException("Reserva não encontrada: " + idReserva));
    }

    // package-private (não private) pra dar pra testar direto, sem passar pela mensagem/repositório.
    ResultadoHandler confirmar(Reserva reserva) {
        return switch (servicoExterno.confirmar(reserva.getIdExterno())) {
            case Confirmacao.Confirmada c -> {
                log.info("Reserva {} confirmada", reserva.getId());
                repositorio.transicionar(reserva.getId(), TransicaoReserva.CONFIRMAR);
                yield ResultadoHandler.ack(Encaminhamento.PARA_FRENTE);
            }
            // Falha de negócio: guarda WHERE confirmado=false do reservas-externo rejeitou — reserva não existe
            // mais/expirou/já foi confirmada. Resposta definitiva, não é ambíguo. Ver docs/purchase-flow-design.md.
            case Confirmacao.NaoConfirmavel n -> {
                log.info("Reserva {} não confirmável no externo: compensação pra trás", reserva.getId());
                // TODO status de falha ainda sem nome — docs/todo.md
                yield ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
            }
            // Timeout/infra/5xx: não dá pra saber se o confirmar aconteceu do outro lado. Ambíguo até existir
            // o endpoint `consultar` + a task de retentativa (ver docs/todo.md); por ora só ack e não avança
            // em nenhuma direção — mensagem fica "perdida" até esse trabalho existir.
            case Confirmacao.Ambigua a -> {
                log.error("Falha ambígua ao confirmar a reserva {}: mensagem parada", reserva.getId(), a.causa());
                yield ResultadoHandler.ack(Encaminhamento.NENHUM);
            }
        };
    }

    // package-private, mesmo motivo de confirmar() acima.
    // Quem recebe DESFACA confirmou antes e não foi quem falhou: volta pra pré-reserva. A compensação
    // segue pra trás em qualquer desfecho daqui.
    ResultadoHandler reverter(Reserva reserva) {
        switch (servicoExterno.desconfirmar(reserva.getIdExterno())) {
            case Desconfirmacao.Desconfirmada d -> {
                log.info("Reserva {} revertida pra pré-reserva", reserva.getId());
                repositorio.transicionar(reserva.getId(), TransicaoReserva.REVERTER);
            }
            // Lá já não está confirmada (ex.: DESFACA repetido) — o externo é a fonte da verdade
            case Desconfirmacao.JaNaoConfirmada j -> {
                log.info("Reserva {} já não estava confirmada no externo", reserva.getId());
                repositorio.transicionar(reserva.getId(), TransicaoReserva.REVERTER);
            }
            // TODO falha ambígua: confirmada não tem TTL lá, pode ficar presa — robustez em docs/todo.md
            case Desconfirmacao.Ambigua a ->
                log.error("Falha ao reverter a reserva {}, seguindo pra trás", reserva.getId(), a.causa());
        }

        return ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
    }

}
