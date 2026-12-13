package com.derso.arquitetura.pagamentointerno.sagas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.pagamentointerno.PagamentoExternoService;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Estorno;
import com.derso.arquitetura.pagamentointerno.PagamentoRepository;
import com.derso.arquitetura.pagamentointerno.entity.Pagamento;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;
import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.MensagemSaga;
import com.derso.arquitetura.sagas.Messaging;
import com.derso.arquitetura.sagas.ResultadoHandler;
import com.derso.arquitetura.sagas.RetornoBroker;

class PagamentoSagasTest {

    private final PagamentoExternoService servicoExterno = mock(PagamentoExternoService.class);
    private final PagamentoRepository repositorio = mock(PagamentoRepository.class);
    private final PagamentoSagas pagamentoSagas = new PagamentoSagas(servicoExterno, repositorio);

    @Test
    void reverterPagoEstornaReabreALinhaEDevolveAckParaTras() {
        Pagamento pagamento = pagamento(StatusPagamento.PAGO);
        UUID id = pagamento.getId();
        UUID idExterno = pagamento.getIdExterno();
        when(servicoExterno.estornar(idExterno)).thenReturn(new Estorno.Estornado());

        ResultadoHandler resultado = pagamentoSagas.reverter(pagamento);

        verify(repositorio).reabrirAposEstorno(eq(id), eq(idExterno), any());
        assertEquals(RetornoBroker.ACK, resultado.retornoBroker());
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    @Test
    void reverterJaReabertoNaoEstornaDeNovoESegueParaTras() {
        Pagamento pagamento = pagamento(StatusPagamento.CRIANDO);

        ResultadoHandler resultado = pagamentoSagas.reverter(pagamento);

        verify(servicoExterno, never()).estornar(any());
        assertEquals(Encaminhamento.PARA_TRAS, resultado.encaminhamento());
    }

    // Desfecho provisório — erro catastrófico em aberto
    @Test
    void falhaNoEstornoVaiPraFilaDeErrosSemReverterNada() {
        Pagamento pagamento = pagamento(StatusPagamento.PAGO);
        when(servicoExterno.estornar(pagamento.getIdExterno())).thenReturn(new Estorno.Ambigua(new ResourceAccessException("gateway fora")));

        ResultadoHandler resultado = pagamentoSagas.reverter(pagamento);

        verify(repositorio, never()).reabrirAposEstorno(any(), any(), any());
        assertEquals(RetornoBroker.NACK_DLQ, resultado.retornoBroker());
        assertEquals(Encaminhamento.NENHUM, resultado.encaminhamento());
    }

    @Test
    void estornoSemEstornadoNoGatewayTambemVaiPraFilaDeErros() {
        Pagamento pagamento = pagamento(StatusPagamento.PAGO);
        when(servicoExterno.estornar(pagamento.getIdExterno())).thenReturn(new Estorno.NaoEstornado("status PAGO"));

        ResultadoHandler resultado = pagamentoSagas.reverter(pagamento);

        verify(repositorio, never()).reabrirAposEstorno(any(), any(), any());
        assertEquals(RetornoBroker.NACK_DLQ, resultado.retornoBroker());
    }

    @Test
    void executeSegueParaFrenteSemChamarOGateway() {
        Pagamento pagamento = pagamento(StatusPagamento.PAGO);
        when(repositorio.findById(pagamento.getId())).thenReturn(Optional.of(pagamento));

        ResultadoHandler resultado = pagamentoSagas.executar(mensagem(Messaging.EXECUTE, pagamento.getId()));

        verify(servicoExterno, never()).estornar(any());
        assertEquals(Encaminhamento.PARA_FRENTE, resultado.encaminhamento());
    }

    @Test
    void mensagemSemIdPagamentoLanca() {
        assertThrows(IllegalArgumentException.class,
            () -> pagamentoSagas.desfazer(new MensagemSaga("pagamento", Map.of("tipo", Messaging.DESFACA))));
    }

    // como chega do broker: UUID serializado como string
    private static MensagemSaga mensagem(double tipo, UUID idPagamento) {
        return new MensagemSaga("pagamento", Map.of("tipo", tipo, "idPagamento", idPagamento.toString()));
    }

    private static Pagamento pagamento(StatusPagamento status) {
        Pagamento pagamento = mock(Pagamento.class);
        when(pagamento.getId()).thenReturn(UUID.randomUUID());
        when(pagamento.getIdExterno()).thenReturn(UUID.randomUUID());
        when(pagamento.getStatus()).thenReturn(status);
        return pagamento;
    }

}
