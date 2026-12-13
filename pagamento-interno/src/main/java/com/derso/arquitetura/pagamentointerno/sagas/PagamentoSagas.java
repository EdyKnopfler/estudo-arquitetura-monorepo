package com.derso.arquitetura.pagamentointerno.sagas;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.derso.arquitetura.pagamentointerno.PagamentoExternoService;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Estorno;
import com.derso.arquitetura.pagamentointerno.PagamentoRepository;
import com.derso.arquitetura.pagamentointerno.entity.Pagamento;
import com.derso.arquitetura.pagamentointerno.entity.TransicaoPagamento;
import com.derso.arquitetura.sagas.Encaminhamento;
import com.derso.arquitetura.sagas.MensagemSaga;
import com.derso.arquitetura.sagas.NoSaga;
import com.derso.arquitetura.sagas.ResultadoHandler;

import jakarta.persistence.EntityNotFoundException;

@Component
@Profile("sagas")
public class PagamentoSagas implements NoSaga {

    private static final Logger log = LoggerFactory.getLogger(PagamentoSagas.class);

    private final PagamentoExternoService servicoExterno;
    private final PagamentoRepository repositorio;

    public PagamentoSagas(PagamentoExternoService servicoExterno, PagamentoRepository repositorio) {
        this.servicoExterno = servicoExterno;
        this.repositorio = repositorio;
    }

    // A cobrança já aconteceu no gateway (webhook gravou PAGO), só segue a cadeia
    @Override
    public ResultadoHandler executar(MensagemSaga mensagem) {
        Pagamento pagamento = pagamento(mensagem);
        log.info("Pagamento {} pago, seguindo", pagamento.getId());
        return ResultadoHandler.ack(Encaminhamento.PARA_FRENTE);
    }

    @Override
    public ResultadoHandler desfazer(MensagemSaga mensagem) {
        return reverter(pagamento(mensagem));
    }

    private Pagamento pagamento(MensagemSaga mensagem) {
        UUID idPagamento = mensagem.uuid("idPagamento");
        return repositorio.findById(idPagamento)
            .orElseThrow(() -> new EntityNotFoundException("Pagamento não encontrado: " + idPagamento));
    }

    // package-private pra testar direto, sem passar pela mensagem/repositório (mesmo padrão de ReservasSagas)
    ResultadoHandler reverter(Pagamento pagamento) {
        // Fora de PAGO: já revertido (DESFACA repetido) — nada a estornar
        if (!TransicaoPagamento.REABRIR_APOS_ESTORNO.aceita(pagamento.getStatus())) {
            log.info("Pagamento {} já revertido ({}), seguindo", pagamento.getId(), pagamento.getStatus());
            return ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
        }

        // TODO erro catastrófico (cliente cobrado sem viagem) — desfecho em aberto, docs/to-decide.md.
        // Provisório: mensagem pra fila de erros, sem reverter a sessão.
        switch (servicoExterno.estornar(pagamento.getIdExterno())) {
            case Estorno.Estornado e -> { }
            case Estorno.NaoEstornado n -> {
                log.error("Estorno do pagamento {} recusado: {}", pagamento.getId(), n.detalhe());
                return ResultadoHandler.nackDlq(Encaminhamento.NENHUM);
            }
            case Estorno.Ambigua a -> {
                log.error("Falha ao estornar o pagamento {}", pagamento.getId(), a.causa());
                return ResultadoHandler.nackDlq(Encaminhamento.NENHUM);
            }
        }

        repositorio.reabrirAposEstorno(pagamento.getId(), pagamento.getIdExterno(), UUID.randomUUID());
        log.info("Pagamento {} estornado", pagamento.getId());
        return ResultadoHandler.ack(Encaminhamento.PARA_TRAS);
    }

}
