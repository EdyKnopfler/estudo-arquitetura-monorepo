package com.derso.arquitetura.sessaocompra.sagas;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.MensagemSaga;
import com.derso.arquitetura.sagas.NoSaga;
import com.derso.arquitetura.sagas.ResultadoHandler;
import com.derso.arquitetura.sessaocompra.SessaoCompraService;

// Uma fila pras duas pontas, decide pelo tipo — docs/purchase-flow-design.md#saga-estendida--sessaocompra-como-bookend-do-anel.
// Sem fila anterior nem próxima: nada segue daqui.
@Component
@Profile("sagas")
public class SessaoCompraSagas implements NoSaga {

    private static final Logger log = LoggerFactory.getLogger(SessaoCompraSagas.class);

    private final SessaoCompraService servico;

    public SessaoCompraSagas(SessaoCompraService servico) {
        this.servico = servico;
    }

    @Override
    public ResultadoHandler executar(MensagemSaga mensagem) {
        UUID idSessao = mensagem.uuid("idSessaoCompra");
        return desfecho(servico.viagemReservada(idSessao), idSessao, "viagem reservada");
    }

    @Override
    public ResultadoHandler desfazer(MensagemSaga mensagem) {
        UUID idSessao = mensagem.uuid("idSessaoCompra");
        return desfecho(servico.voltarAoPedido(idSessao), idSessao, "voltou ao pedido");
    }

    private static ResultadoHandler desfecho(boolean feito, UUID idSessao, String acao) {
        if (!feito) {
            // TODO sessão fora de PAGAMENTO_EFETUADO (ex.: PUT da sessão ainda com o job de pendências) — caso não
            // tratado. Provisório: fila de erros sem encaminhar; exceção aqui dispararia DESFACA e estornaria tudo.
            log.error("Sessão {} fora do estado esperado", idSessao);
            return ResultadoHandler.nackDlq(Encaminhamento.NENHUM);
        }
        log.info("Sessão {}: {}", idSessao, acao);
        return ResultadoHandler.ack(Encaminhamento.NENHUM);
    }

}
