package com.derso.arquitetura.sessaocompra;

import static com.derso.arquitetura.sessaocompra.entity.TransicaoSessaoCompra.*;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.derso.arquitetura.sessaocompra.app.dto.AvisoPagamentoResponse;
import com.derso.arquitetura.sessaocompra.app.dto.AvisoPagamentoResponse.Desfecho;
import com.derso.arquitetura.sessaocompra.app.dto.EtapaCompra;
import com.derso.arquitetura.sessaocompra.app.dto.IniciarPagamentoResponse;
import com.derso.arquitetura.sessaocompra.dto.CancelamentoDTO;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompra;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompraStatus;
import com.derso.arquitetura.sessaocompra.entity.TransicaoSessaoCompra;
import com.derso.arquitetura.sessaocompra.pagamentointerno.PagamentoInternoClient;
import com.derso.arquitetura.sessaocompra.pagamentointerno.PagamentoInternoClient.SituacaoPagamento;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoClient;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoClient.PreReserva;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoHotelClient;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoVooClient;
import com.derso.arquitetura.webbase.config.BusinessException;

import jakarta.persistence.EntityNotFoundException;

@Service
public class SessaoCompraService {

    private static final Logger log = LoggerFactory.getLogger(SessaoCompraService.class);

    private final SessaoCompraRepository repositorio;
    private final ReservasInternoHotelClient reservasInternoHotelClient;
    private final ReservasInternoVooClient reservasInternoVooClient;
    private final PagamentoInternoClient pagamentoInternoClient;
    private final TransactionTemplate transactionTemplate;

    public SessaoCompraService(
        SessaoCompraRepository repositorio,
        ReservasInternoHotelClient reservasInternoHotelClient,
        ReservasInternoVooClient reservasInternoVooClient,
        PagamentoInternoClient pagamentoInternoClient,
        PlatformTransactionManager transactionManager
    ) {
        this.repositorio = repositorio;
        this.reservasInternoHotelClient = reservasInternoHotelClient;
        this.reservasInternoVooClient = reservasInternoVooClient;
        this.pagamentoInternoClient = pagamentoInternoClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Transactional
    public UUID criar(UUID idCliente) {
        SessaoCompra novaSessao = new SessaoCompra(idCliente);
        repositorio.save(novaSessao);
        return novaSessao.getId();
    }

    // Nunca chamar reservas-interno dentro de transação (convenção de ReservasService).
    // Ver docs/purchase-flow-design.md.

    public void definirHotel(UUID id, UUID idCliente) {
        SessaoCompra sessao = buscarSessaoParaEscolha(id);
        validarSessaoAtiva(sessao);

        UUID idReservaAtual = sessao.getIdReservaHotel();
        UUID idReserva = idDaPreReserva(idReservaAtual == null
            ? reservasInternoHotelClient.criar(idCliente)
            : reservasInternoHotelClient.trocar(idReservaAtual, idCliente));

        int linhas = transactionTemplate.execute(status -> repositorio.atualizarHotel(id, idReserva));
        if (linhas == 0) {
            throw new BusinessException("Sessão de compra não aceita mais alterações");
        }
    }

    public void definirVooIda(UUID id, UUID idCliente) {
        SessaoCompra sessao = buscarSessaoParaEscolha(id);
        validarSessaoAtiva(sessao);

        UUID idReservaAtual = sessao.getIdReservaVooIda();
        UUID idReserva = idDaPreReserva(idReservaAtual == null
            ? reservasInternoVooClient.criar(idCliente)
            : reservasInternoVooClient.trocar(idReservaAtual, idCliente));

        int linhas = transactionTemplate.execute(status -> repositorio.atualizarVooIda(id, idReserva));
        if (linhas == 0) {
            throw new BusinessException("Sessão de compra não aceita mais alterações");
        }
    }

    public void definirVooVolta(UUID id, UUID idCliente) {
        SessaoCompra sessao = buscarSessaoParaEscolha(id);
        validarSessaoAtiva(sessao);

        UUID idReservaAtual = sessao.getIdReservaVooVolta();
        UUID idReserva = idDaPreReserva(idReservaAtual == null
            ? reservasInternoVooClient.criar(idCliente)
            : reservasInternoVooClient.trocar(idReservaAtual, idCliente));

        int linhas = transactionTemplate.execute(status -> repositorio.atualizarVooVolta(id, idReserva));
        if (linhas == 0) {
            throw new BusinessException("Sessão de compra não aceita mais alterações");
        }
    }

    // Falha ambígua propaga: o front repete a escolha
    private static UUID idDaPreReserva(PreReserva preReserva) {
        return switch (preReserva) {
            case PreReserva.Feita f -> f.idReserva();
            case PreReserva.Ambigua a -> throw a.causa();
        };
    }

    private SessaoCompra buscarSessaoParaEscolha(UUID id) {
        return repositorio.findById(id)
            .orElseThrow(() -> new EntityNotFoundException("Sessão de compra não encontrada: " + id));
    }

    private void validarSessaoAtiva(SessaoCompra sessao) {
        if (!ESCOLHER_ITEM.aceita(sessao.getStatus())) {
            throw new BusinessException("Sessão de compra não está mais aceitando alterações: " + sessao.getStatus());
        }
    }

    // Mesmo formato do laço de PagamentoService — docs/state-handling.md#laço-de-decisão
    enum PassoPagamento { INICIAR, PEDIR_PAGAMENTO, JA_PAGO, JA_RESERVADA, INCOMPLETA, ENCERRADA }

    // Só INICIAR muda o estado e volta pro laço; o resto encerra a chamada
    private static final int MAX_PASSOS_PAGAMENTO = 3;

    // Nunca chamar pagamento-interno dentro de transação (mesma convenção de reservas-interno acima).
    // Falha não reverte a sessão, e já iniciado repete o PUT (pagamento-interno guarda a URL) —
    // ver docs/purchase-flow-design.md#cadeia-idempotente.
    public IniciarPagamentoResponse iniciarPagamento(UUID id) {
        for (int i = 0; i < MAX_PASSOS_PAGAMENTO; i++) {
            SessaoCompra sessao = repositorio.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Sessão de compra não encontrada: " + id));

            switch (decidirPagamento(sessao.getStatus(), sessao.temTodasAsReservas())) {
                // Sem linha afetada, outra chamada mudou a sessão antes: a próxima volta decide
                case INICIAR -> transactionTemplate.execute(status -> repositorio.iniciarPagamento(id));
                case PEDIR_PAGAMENTO -> {
                    return pedirPagamento(sessao);
                }
                // Já está lá (ou além): responde a etapa atual, não é erro — docs/state-driven-endpoints.md
                case JA_PAGO -> {
                    return new IniciarPagamentoResponse(EtapaCompra.JA_PAGO, null, null);
                }
                case JA_RESERVADA -> {
                    return new IniciarPagamentoResponse(EtapaCompra.VIAGEM_RESERVADA, null, null);
                }
                case INCOMPLETA -> throw new BusinessException("Sessão de compra incompleta: faltam reservas de hotel e/ou voo");
                case ENCERRADA -> throw new BusinessException("Sessão de compra não está mais aceitando alterações: " + sessao.getStatus());
            }
        }

        throw new IllegalStateException("Início do pagamento da sessão " + id + " não convergiu em " + MAX_PASSOS_PAGAMENTO + " passos");
    }

    static PassoPagamento decidirPagamento(SessaoCompraStatus status, boolean temTodasAsReservas) {
        return switch (status) {
            case INICIADA -> temTodasAsReservas ? PassoPagamento.INICIAR : PassoPagamento.INCOMPLETA;
            // Já iniciado: repete o PUT
            case CRIANDO_PAGAMENTO, EFETUANDO_PAGAMENTO, PAGAMENTO_RECUSADO -> PassoPagamento.PEDIR_PAGAMENTO;
            case PAGAMENTO_EFETUADO -> PassoPagamento.JA_PAGO;
            case VIAGEM_RESERVADA -> PassoPagamento.JA_RESERVADA;
            case ERRO, CANCELANDO, CANCELADA, FALHA_CANCELAMENTO -> PassoPagamento.ENCERRADA;
        };
    }

    private IniciarPagamentoResponse pedirPagamento(SessaoCompra sessao) {
        UUID id = sessao.getId();
        var situacao = pagamentoInternoClient.criar(
            id, sessao.getIdReservaHotel(), sessao.getIdReservaVooIda(), sessao.getIdReservaVooVolta()
        );

        return switch (situacao) {
            case SituacaoPagamento.AguardandoPagamento a -> {
                transactionTemplate.execute(status -> repositorio.transicionar(id, CONFIRMAR_CRIACAO_PAGAMENTO));
                yield new IniciarPagamentoResponse(EtapaCompra.PAGAR, a.urlPagamento(), a.vencimento());
            }
            // Só responde: o status da sessão fecha pelo fluxo do webhook, não pela retentativa
            case SituacaoPagamento.Pago p -> new IniciarPagamentoResponse(EtapaCompra.JA_PAGO, null, null);
            // Outra chamada ainda em voo no pagamento-interno; a sessão segue em CRIANDO_PAGAMENTO
            case SituacaoPagamento.EmCriacao e -> new IniciarPagamentoResponse(EtapaCompra.AGUARDAR, null, null);
            case SituacaoPagamento.Recusado r -> {
                log.warn("pagamento-interno recusou criar o pagamento da sessão {}: {} {} — status mantido", id, r.status(), r.corpo());
                throw new BusinessException("Falha ao iniciar pagamento, tente novamente");
            }
            case SituacaoPagamento.Ambiguo a -> {
                log.warn("Falha ao criar pagamento para sessão {}, status mantido", id, a.causa());
                throw new BusinessException("Falha ao iniciar pagamento, tente novamente");
            }
        };
    }

    // Chamado pelo TimeoutTask, com a sessão já marcada CANCELANDO. Prazo é só do job: a requisição
    // só olha o status — docs/state-driven-endpoints.md. Falha ao desfazer fica em FALHA_CANCELAMENTO.
    public void desfazerPreReservas(CancelamentoDTO sessao) {
        try {
            if (sessao.idReservaHotel() != null) {
                cancelarPreReserva(reservasInternoHotelClient, sessao.idReservaHotel());
            }
            if (sessao.idReservaVooIda() != null) {
                cancelarPreReserva(reservasInternoVooClient, sessao.idReservaVooIda());
            }
            if (sessao.idReservaVooVolta() != null) {
                cancelarPreReserva(reservasInternoVooClient, sessao.idReservaVooVolta());
            }
            concluirCancelamento(sessao.id(), CONCLUIR_CANCELAMENTO);
        } catch (Exception e) {
            log.warn("Falha ao desfazer pré-reservas da sessão expirada {}", sessao.id(), e);
            concluirCancelamento(sessao.id(), FALHAR_CANCELAMENTO);
        }
    }

    // Só o job mexe em CANCELANDO: 0 linhas é sempre imprevisto — docs/state-handling.md#transição-que-não-pega
    private void concluirCancelamento(UUID id, TransicaoSessaoCompra transicao) {
        if (repositorio.transicionar(id, transicao) == 0) {
            log.error("{} na sessão {} não pegou: sessão fora de CANCELANDO", transicao, id);
        }
    }

    // Falha ambígua lança: desfazerPreReservas marca FALHA_CANCELAMENTO
    private static void cancelarPreReserva(ReservasInternoClient cliente, UUID idReserva) {
        switch (cliente.cancelar(idReserva)) {
            case ReservasInternoClient.Cancelamento.Cancelada c -> { }
            case ReservasInternoClient.Cancelamento.Ambigua a -> throw a.causa();
        }
    }

    // TODO SESSAO_ENCERRADA é confirmação tardia: estornar — docs/todo.md
    @Transactional
    public AvisoPagamentoResponse pagamentoEfetuado(UUID id) {
        return avisarPagamento(id, EFETUAR_PAGAMENTO, Desfecho.EFETUADO, SessaoCompraService::desfechoSemTransicaoDoEfetuado);
    }

    @Transactional
    public AvisoPagamentoResponse pagamentoRecusado(UUID id) {
        return avisarPagamento(id, RECUSAR_PAGAMENTO, Desfecho.RECUSADO, SessaoCompraService::desfechoSemTransicaoDoRecusado);
    }

    // "0 linhas": relê e responde o desfecho pelo status encontrado — docs/state-handling.md#transição-que-não-pega
    private AvisoPagamentoResponse avisarPagamento(
        UUID id, TransicaoSessaoCompra transicao, Desfecho aplicado, Function<SessaoCompraStatus, Desfecho> semTransicao
    ) {
        if (repositorio.transicionar(id, transicao) == 1) {
            return new AvisoPagamentoResponse(aplicado, transicao.destino());
        }
        SessaoCompraStatus status = repositorio.findById(id)
            .orElseThrow(() -> new EntityNotFoundException("Sessão de compra não encontrada: " + id))
            .getStatus();
        Desfecho desfecho = semTransicao.apply(status);
        if (desfecho == Desfecho.SESSAO_ENCERRADA) {
            log.warn("{} na sessão {}: sessão em {}, responde {}", transicao, id, status, desfecho);
        } else {
            log.info("{} na sessão {}: sessão em {}, responde {}", transicao, id, status, desfecho);
        }
        return new AvisoPagamentoResponse(desfecho, status);
    }

    // Imprevisto falha alto até ganhar tratamento — docs/state-driven-endpoints.md
    static Desfecho desfechoSemTransicaoDoEfetuado(SessaoCompraStatus status) {
        return switch (status) {
            case PAGAMENTO_EFETUADO, VIAGEM_RESERVADA -> Desfecho.JA_EFETUADO;
            case CANCELANDO, CANCELADA, FALHA_CANCELAMENTO, ERRO -> Desfecho.SESSAO_ENCERRADA;
            case INICIADA, CRIANDO_PAGAMENTO, EFETUANDO_PAGAMENTO, PAGAMENTO_RECUSADO ->
                throw new IllegalStateException("Pagamento efetuado não tratado com a sessão em " + status);
        };
    }

    // Pago ganha da recusa (reconciliação a favor da venda): responde o estado, sem mexer
    static Desfecho desfechoSemTransicaoDoRecusado(SessaoCompraStatus status) {
        return switch (status) {
            case PAGAMENTO_RECUSADO -> Desfecho.JA_RECUSADO;
            case PAGAMENTO_EFETUADO, VIAGEM_RESERVADA -> Desfecho.JA_EFETUADO;
            case CANCELANDO, CANCELADA, FALHA_CANCELAMENTO, ERRO -> Desfecho.SESSAO_ENCERRADA;
            case INICIADA, CRIANDO_PAGAMENTO, EFETUANDO_PAGAMENTO ->
                throw new IllegalStateException("Pagamento recusado não tratado com a sessão em " + status);
        };
    }

    // Pontas da SAGA (papel sagas). false = sessão fora do estado esperado, caso ainda não tratado
    public boolean viagemReservada(UUID id) {
        return repositorio.transicionar(id, RESERVAR_VIAGEM) == 1;
    }

    public boolean voltarAoPedido(UUID id) {
        SessaoCompra sessao = repositorio.findById(id)
            .orElseThrow(() -> new EntityNotFoundException("Sessão de compra não encontrada: " + id));
        return repositorio.voltarAoPedido(id, sessao.prazoAoVoltarPraIniciada(Instant.now())) == 1;
    }

}
