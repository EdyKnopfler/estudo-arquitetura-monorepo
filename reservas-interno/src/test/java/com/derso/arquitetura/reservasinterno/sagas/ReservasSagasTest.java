package com.derso.arquitetura.reservasinterno.sagas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.reservasinterno.ReservasExternoService;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Confirmacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Desconfirmacao;
import com.derso.arquitetura.reservasinterno.ReservasRepository;
import com.derso.arquitetura.reservasinterno.entity.Reserva;
import com.derso.arquitetura.reservasinterno.entity.TransicaoReserva;
import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.MensagemSaga;
import com.derso.arquitetura.sagas.Messaging;
import com.derso.arquitetura.sagas.ResultadoHandler;
import com.derso.arquitetura.sagas.RetornoBroker;

class ReservasSagasTest {

    private final ReservasExternoService servicoExterno = mock(ReservasExternoService.class);
    private final ReservasRepository repositorio = mock(ReservasRepository.class);
    private final ReservasSagas reservasSagas;

    ReservasSagasTest() {
        reservasSagas = new ReservasSagas(new ConsumersSaga(List.of(
            new ConsumersSaga.Consumer("voo-ida", "idReservaVooIda"),
            new ConsumersSaga.Consumer("voo-volta", "idReservaVooVolta"))), servicoExterno, repositorio);
    }

    @Test
    void confirmarComSucessoChamaExternoEDevolveAckParaFrente() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.confirmar(idExterno)).thenReturn(new Confirmacao.Confirmada());

        ResultadoHandler resultado = reservasSagas.confirmar(reserva);

        verify(servicoExterno).confirmar(idExterno);
        verify(repositorio).transicionar(reserva.getId(), TransicaoReserva.CONFIRMAR);
        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.PARA_FRENTE, resultado.encaminhamento());
    }

    @Test
    void confirmarComNotFoundEhFalhaDeNegocioDevolveAckParaTras() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);

        when(servicoExterno.confirmar(idExterno)).thenReturn(new Confirmacao.NaoConfirmavel());

        ResultadoHandler resultado = reservasSagas.confirmar(reserva);

        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    @Test
    void confirmarComFalhaDeInfraEhFalhaGeralDevolveAckSemEncaminhamento() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);

        when(servicoExterno.confirmar(idExterno)).thenReturn(new Confirmacao.Ambigua(HttpServerErrorException.create(
            HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY, new byte[0], null
        )));

        ResultadoHandler resultado = reservasSagas.confirmar(reserva);

        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.NENHUM, resultado.encaminhamento());
    }

    @Test
    void confirmarComTimeoutTambemEhFalhaGeral() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);

        when(servicoExterno.confirmar(idExterno)).thenReturn(new Confirmacao.Ambigua(new ResourceAccessException("timeout")));

        ResultadoHandler resultado = reservasSagas.confirmar(reserva);

        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.NENHUM, resultado.encaminhamento());
    }

    // Imprevisto sai como exceção: o Messaging dá nack e dispara a compensação — docs/saga-choreography.md
    @Test
    void recusaNaoTratadaAoConfirmarLanca() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.confirmar(idExterno)).thenThrow(new IllegalStateException("Recusa não tratada em confirmar reserva: 401"));

        assertThrows(IllegalStateException.class, () -> reservasSagas.confirmar(reserva));
    }

    @Test
    void falhaLocalDepoisDeConfirmarNoExternoLanca() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.confirmar(idExterno)).thenReturn(new Confirmacao.Confirmada());
        when(repositorio.transicionar(reserva.getId(), TransicaoReserva.CONFIRMAR)).thenThrow(new RuntimeException("banco fora"));

        assertThrows(RuntimeException.class, () -> reservasSagas.confirmar(reserva));
    }

    @Test
    void reverterComSucessoDesconfirmaVoltaPraPreReservaEDevolveAckParaTras() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.desconfirmar(idExterno)).thenReturn(new Desconfirmacao.Desconfirmada());

        ResultadoHandler resultado = reservasSagas.reverter(reserva);

        verify(servicoExterno).desconfirmar(idExterno);
        verify(repositorio).transicionar(reserva.getId(), TransicaoReserva.REVERTER);
        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    @Test
    void reverterJaDesconfirmadaNoExternoVoltaPraPreReservaMesmoAssim() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.desconfirmar(idExterno)).thenReturn(new Desconfirmacao.JaNaoConfirmada());

        ResultadoHandler resultado = reservasSagas.reverter(reserva);

        verify(repositorio).transicionar(reserva.getId(), TransicaoReserva.REVERTER);
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    @Test
    void reverterComFalhaAmbiguaNaoMexeNoStatusMasSegueParaTras() {
        UUID idExterno = UUID.randomUUID();
        Reserva reserva = new Reserva(UUID.randomUUID(), idExterno);
        when(servicoExterno.desconfirmar(idExterno)).thenReturn(new Desconfirmacao.Ambigua(new ResourceAccessException("reservas-externo indisponível")));

        ResultadoHandler resultado = reservasSagas.reverter(reserva);

        verify(repositorio, never()).transicionar(any(), any(TransicaoReserva.class));
        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    @Test
    void cadaNoLeASuaReservaPeloCampoid() {
        Reserva ida = new Reserva(UUID.randomUUID(), UUID.randomUUID());
        Reserva volta = new Reserva(UUID.randomUUID(), UUID.randomUUID());
        when(repositorio.findById(ida.getId())).thenReturn(Optional.of(ida));
        when(repositorio.findById(volta.getId())).thenReturn(Optional.of(volta));
        when(servicoExterno.confirmar(any())).thenReturn(new Confirmacao.Confirmada());
        // como chega do broker: UUID serializado como string
        Map<String, Object> campos = Map.of(
            "tipo", Messaging.EXECUTE, "idReservaVooIda", ida.getId().toString(), "idReservaVooVolta", volta.getId().toString());

        reservasSagas.executar(new MensagemSaga("voo-volta", campos));

        verify(servicoExterno).confirmar(volta.getIdExterno());
        verify(servicoExterno, never()).confirmar(ida.getIdExterno());
    }

    @Test
    void filaSemCampoidLanca() {
        assertThrows(IllegalStateException.class,
            () -> reservasSagas.executar(new MensagemSaga("hotel", Map.of("tipo", Messaging.EXECUTE))));
    }

    // Lança: o Messaging trata como erro não capturado (nack + DESFACA pra trás)
    @Test
    void mensagemSemOIdDaReservaDoNoLanca() {
        Map<String, Object> soAVolta = Map.of("tipo", Messaging.EXECUTE, "idReservaVooVolta", UUID.randomUUID().toString());

        assertThrows(IllegalArgumentException.class, () -> reservasSagas.executar(new MensagemSaga("voo-ida", soAVolta)));
    }

}
