package com.derso.arquitetura.pagamentointerno;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.derso.arquitetura.pagamentointerno.dto.WebhookRequest;
import com.derso.arquitetura.pagamentointerno.entity.Pagamento;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient.AvisoEfetuado;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient.AvisoRecusado;
import com.derso.arquitetura.sagas.Messaging;

// Desenho (intenções gravadas antes de qualquer chamada de rede): docs/purchase-flow-design.md#dual-write-no-webhook
@Service
@Profile({ "web", "pendencias" })
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);

    // Bem acima de uma execução (chamada a sessaocompra + publicação): passou disso, quem ocupou caiu
    public static final Duration JANELA_INTENCOES = Duration.ofMinutes(1);

    private final TransactionTemplate transactionTemplate;
    private final PagamentoRepository repositorio;
    private final SessaoCompraClient sessaoCompra;
    private final Messaging sagas;
    private final String filaPagamento;

    public WebhookService(
        PlatformTransactionManager transactionManager,
        PagamentoRepository repositorio,
        SessaoCompraClient sessaoCompra,
        Messaging sagas,
        @Value("${sagas.estafila}") String filaPagamento
    ) throws IOException {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.repositorio = repositorio;
        this.sessaoCompra = sessaoCompra;
        this.sagas = sagas;
        this.filaPagamento = filaPagamento;
        sagas.configurarServico(filaPagamento, Optional.empty(), Optional.empty());
    }

    public void receber(WebhookRequest aviso) {
        UUID idTransacao = aviso.idTransacao();
        // TODO idTransacao de tentativa anterior (renovada) não acha linha — correlação em docs/to-decide.md
        Pagamento pagamento = repositorio.findByIdExterno(idTransacao)
            .orElseThrow(() -> new IllegalStateException("Webhook sem pagamento correspondente: " + idTransacao));

        switch (aviso.situacao()) {
            case PAGO -> pago(pagamento);
            case RECUSADO -> recusado(pagamento);
            case DESCONHECIDO -> throw new IllegalStateException(
                "Status de webhook não tratado para " + pagamento.getId() + ": " + aviso.status());
        }
    }

    private void pago(Pagamento pagamento) {
        int linhas = transactionTemplate.execute(status ->
            repositorio.registrarPago(pagamento.getId(), pagamento.getIdExterno(), Instant.now())
        );
        if (linhas == 0) {
            log.info("Webhook pago repetido para {}, ignorado", pagamento.getId());
            return;
        }
        executarIntencoes(pagamento.getId());
    }

    // Sem intenção: perder o aviso só deixa a sessão em EFETUANDO_PAGAMENTO
    private void recusado(Pagamento pagamento) {
        if (pagamento.getStatus() != StatusPagamento.AGUARDANDO_PAGAMENTO) {
            log.info("Webhook recusado para {} em {}, ignorado", pagamento.getId(), pagamento.getStatus());
            return;
        }
        switch (sessaoCompra.pagamentoRecusado(pagamento.getIdSessaoCompra())) {
            case AvisoRecusado.Registrado r -> { }
            case AvisoRecusado.NaoAplicado n -> log.warn("Recusa do pagamento {} não aplicada na sessão {}: {} (sessão em {})",
                pagamento.getId(), pagamento.getIdSessaoCompra(), n.desfecho(), n.status());
            case AvisoRecusado.Ambiguo a -> throw a.causa();
        }
    }

    // Chamado pelo job de pendências; executa só se ganhar a ocupação
    public void retomarIntencoes(UUID id) {
        Instant agora = Instant.now();
        int ocupada = transactionTemplate.execute(status ->
            repositorio.ocuparIntencoes(id, agora, agora.minus(JANELA_INTENCOES))
        );
        if (ocupada == 1) {
            executarIntencoes(id);
        }
    }

    // Quem chama já ocupa a linha. Sessão primeiro, mas independentes: falha de uma não impede a outra
    private void executarIntencoes(UUID id) {
        Pagamento pagamento = repositorio.findById(id).orElseThrow();
        try {
            if (pagamento.isSessaoPendente()) {
                try {
                    avisarSessao(pagamento);
                } catch (RuntimeException e) {
                    // A falha ambígua é tratada em avisarSessao: o que chega aqui é imprevisto
                    log.error("Erro imprevisto ao avisar sessaocompra do pagamento {}, fica pendente", id, e);
                }
            }
            if (pagamento.isFilaPendente()) {
                try {
                    sagas.publicar(filaPagamento, mensagemDaSaga(pagamento));
                    transactionTemplate.execute(status -> repositorio.concluirIntencaoFila(id));
                } catch (IOException | RuntimeException e) {
                    log.warn("Falha ao publicar a SAGA do pagamento {}, fica pendente", id, e);
                }
            }
        } finally {
            transactionTemplate.execute(status -> repositorio.liberarIntencoes(id));
        }
    }

    private void avisarSessao(Pagamento pagamento) {
        UUID id = pagamento.getId();
        switch (sessaoCompra.pagamentoEfetuado(pagamento.getIdSessaoCompra())) {
            case AvisoEfetuado.Registrado r -> transactionTemplate.execute(status -> repositorio.concluirIntencaoSessao(id));
            case AvisoEfetuado.SessaoEncerrada e -> {
                // TODO estornar a confirmação tardia; até lá conclui, senão o job retenta pra sempre — docs/todo.md
                log.error("Pagamento {} efetuado com a sessão {} já encerrada (em {}): intenção concluída sem estorno",
                    id, pagamento.getIdSessaoCompra(), e.status());
                transactionTemplate.execute(status -> repositorio.concluirIntencaoSessao(id));
            }
            case AvisoEfetuado.Ambiguo a -> log.warn("Falha ao avisar sessaocompra do pagamento {}, fica pendente", id, a.causa());
        }
    }

    // Só ids internos — docs/purchase-flow-design.md#payload-da-mensagem-da-saga.
    // Rastreio = a sessão: correlaciona os logs de todos os nós, e a republicação do job mantém o mesmo
    private static Map<String, Object> mensagemDaSaga(Pagamento pagamento) {
        return Map.of(
            "tipo", Messaging.EXECUTE,
            "rastreio", pagamento.getIdSessaoCompra().toString(),
            "idPagamento", pagamento.getId(),
            "idSessaoCompra", pagamento.getIdSessaoCompra(),
            "idReservaHotel", pagamento.getIdReservaHotel(),
            "idReservaVooIda", pagamento.getIdReservaVooIda(),
            "idReservaVooVolta", pagamento.getIdReservaVooVolta()
        );
    }

}
