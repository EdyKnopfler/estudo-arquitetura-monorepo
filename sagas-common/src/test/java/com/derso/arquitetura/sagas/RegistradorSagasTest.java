package com.derso.arquitetura.sagas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

// Despacho e envelope, sem broker — o consumo de verdade está em MessagingTest
class RegistradorSagasTest {

    private static final ResultadoHandler EXECUTOU = ResultadoHandler.ack(Encaminhamento.PARA_FRENTE);
    private static final ResultadoHandler DESFEZ = ResultadoHandler.ack(Encaminhamento.PARA_TRAS);

    private final AtomicReference<String> rastreioNoNo = new AtomicReference<>();

    private final NoSaga no = new NoSaga() {
        @Override
        public ResultadoHandler executar(MensagemSaga mensagem) {
            rastreioNoNo.set(MDC.get("rastreio"));
            return EXECUTOU;
        }

        @Override
        public ResultadoHandler desfazer(MensagemSaga mensagem) {
            return DESFEZ;
        }
    };

    @Test
    void despachaPeloTipo() {
        assertSame(EXECUTOU, RegistradorSagas.despachar(no, mensagem(Messaging.EXECUTE)));
        assertSame(DESFEZ, RegistradorSagas.despachar(no, mensagem(Messaging.DESFACA)));
    }

    @Test
    void rastreioNoMdcSoDuranteODespacho() {
        RegistradorSagas.despachar(no, mensagem(Messaging.EXECUTE));

        assertEquals("abc-123", rastreioNoNo.get());
        assertNull(MDC.get("rastreio"));
    }

    @Test
    void tipoDesconhecidoLanca() {
        assertThrows(IllegalArgumentException.class, () -> RegistradorSagas.despachar(no, mensagem(9)));
    }

    @Test
    void uuidLeOCampoELancaSeFaltar() {
        UUID id = UUID.randomUUID();
        // como chega do broker: UUID serializado como string
        MensagemSaga mensagem = new MensagemSaga("hotel", Map.of("idReservaHotel", id.toString()));

        assertEquals(id, mensagem.uuid("idReservaHotel"));
        assertThrows(IllegalArgumentException.class, () -> mensagem.uuid("idReservaVooIda"));
    }

    private static MensagemSaga mensagem(double tipo) {
        return new MensagemSaga("hotel", Map.of("tipo", tipo, "rastreio", "abc-123"));
    }

}
