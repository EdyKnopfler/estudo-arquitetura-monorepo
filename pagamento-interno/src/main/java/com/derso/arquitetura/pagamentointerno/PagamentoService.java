package com.derso.arquitetura.pagamentointerno;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;

import com.derso.arquitetura.pagamentointerno.dto.CriarTransacaoResponse;
import com.derso.arquitetura.pagamentointerno.dto.PagamentoDTO;
import com.derso.arquitetura.pagamentointerno.entity.Pagamento;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;
import com.derso.arquitetura.webbase.config.BusinessException;
import com.derso.arquitetura.webbase.http.TimeoutHttp;

// Desenho (intenção antes do gateway, chave por tentativa): docs/purchase-flow-design.md#criação-do-pagamento.
// Forma do laço de decisão: docs/state-handling.md#laço-de-decisão
@Service
public class PagamentoService {

    // TODO método/valor fixos — regra de precificação ainda não existe (docs/todo.md).
    private static final String METODO_PLACEHOLDER = "cartao";
    private static final BigDecimal VALOR_PLACEHOLDER = new BigDecimal("100.00");

    // StatusPagamento de pagamento-externo (módulo separado, sem tipos compartilhados)
    private static final String STATUS_EXPIRADO_NO_GATEWAY = "EXPIRADO";
    private static final String STATUS_CANCELADO_NO_GATEWAY = "CANCELADO";
    private static final String STATUS_PAGO_NO_GATEWAY = "PAGO";

    // Link a menos disso do vencimento do gateway é renovado, em vez de entregue
    private static final Duration MARGEM_RENOVACAO = Duration.ofMinutes(3);

    // O máximo que uma chamada ao gateway dura (PagamentoExternoService usa TimeoutHttp.padrao):
    // depois disso, a chamada em voo é dada como morta (ex.: processo caiu)
    private static final Duration JANELA_TENTATIVA = TimeoutHttp.CONEXAO.plus(TimeoutHttp.LEITURA);

    // Caminho mais longo sem concorrência: renovar, criar (expirada no gateway), criar de novo
    private static final int MAX_PASSOS = 5;

    enum Passo { ENTREGAR, AGUARDAR, RENOVAR, CRIAR_NO_GATEWAY }

    private final TransactionTemplate transactionTemplate;
    private final PagamentoRepository repositorio;
    private final PagamentoExternoService servicoExterno;

    public PagamentoService(
        PlatformTransactionManager transactionManager,
        PagamentoRepository repositorio,
        PagamentoExternoService servicoExterno
    ) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.repositorio = repositorio;
        this.servicoExterno = servicoExterno;
    }

    public PagamentoDTO criarPagamento(UUID idSessaoCompra, UUID idReservaHotel, UUID idReservaVooIda, UUID idReservaVooVolta) {
        Pagamento pagamento = transactionTemplate.execute(status -> {
            repositorio.criarSeNaoExistir(
                UUID.randomUUID(), idSessaoCompra, idReservaHotel, idReservaVooIda, idReservaVooVolta, UUID.randomUUID()
            );
            return repositorio.findByIdSessaoCompra(idSessaoCompra).orElseThrow();
        });

        // Cada passo muda a linha (ou não, se outra chamada mudou antes); a volta seguinte relê e decide de novo
        for (int i = 0; i < MAX_PASSOS; i++) {
            Passo passo = decidir(pagamento.getStatus(), pagamento.getVencimento(), pagamento.getTentativaEm(), Instant.now());
            Optional<PagamentoDTO> resposta = switch (passo) {
                case ENTREGAR -> Optional.of(PagamentoDTO.de(pagamento));
                case AGUARDAR -> Optional.of(new PagamentoDTO(pagamento.getId(), StatusPagamento.CRIANDO, null, null));
                case RENOVAR -> renovar(pagamento);
                case CRIAR_NO_GATEWAY -> criarNoGateway(pagamento);
            };
            if (resposta.isPresent()) {
                return resposta.get();
            }
            pagamento = repositorio.findById(pagamento.getId()).orElseThrow();
        }

        throw new IllegalStateException("Pagamento " + pagamento.getId() + " não convergiu em " + MAX_PASSOS + " passos");
    }

    // Próximo passo pelo estado da linha — único lugar que olha o status
    static Passo decidir(StatusPagamento status, Instant vencimento, Instant tentativaEm, Instant agora) {
        return switch (status) {
            case AGUARDANDO_PAGAMENTO -> agora.plus(MARGEM_RENOVACAO).isBefore(vencimento) ? Passo.ENTREGAR : Passo.RENOVAR;
            // Outra chamada em voo dentro da janela: quem pede decide se espera e repete
            case CRIANDO -> tentativaEm != null && !tentativaEm.isBefore(agora.minus(JANELA_TENTATIVA))
                ? Passo.AGUARDAR
                : Passo.CRIAR_NO_GATEWAY;
            // Gravado pelo webhook: responde pago; a sessão fecha pela intenção que ele gravou
            case PAGO -> Passo.ENTREGAR;
        };
    }

    // URL só é substituída depois de cancelada ou vencida no gateway.
    // Falha ambígua no cancelar propaga sem mexer na linha: a próxima chamada cancela de novo.
    private Optional<PagamentoDTO> renovar(Pagamento pagamento) {
        CriarTransacaoResponse cancelamento;
        try {
            cancelamento = servicoExterno.cancelar(pagamento.getIdExterno());
        } catch (HttpClientErrorException.Conflict e) {
            // Gateway recusa cancelar transação paga; a consulta confirma. Só responde — a linha
            // não muda, quem fecha o estado é o webhook (docs/purchase-flow-design.md#pagamento-da-sessão-tentativa-trocável)
            CriarTransacaoResponse situacao = servicoExterno.consultar(pagamento.getIdExterno());
            if (!STATUS_PAGO_NO_GATEWAY.equals(situacao.status())) {
                throw new IllegalStateException("Cancelamento recusado sem pagamento para " + pagamento.getId() + ": " + situacao.status());
            }
            return Optional.of(new PagamentoDTO(pagamento.getId(), StatusPagamento.PAGO, null, null));
        }

        // Só o caminho feliz; outro desfecho falha alto até ganhar tratamento — docs/state-driven-endpoints.md
        if (!STATUS_CANCELADO_NO_GATEWAY.equals(cancelamento.status()) && !STATUS_EXPIRADO_NO_GATEWAY.equals(cancelamento.status())) {
            throw new IllegalStateException("Desfecho do cancelamento não tratado para " + pagamento.getId() + ": " + cancelamento.status());
        }

        // Sem linha afetada, uma chamada concorrente já renovou: a próxima volta segue do estado que ela deixou
        transactionTemplate.execute(status ->
            repositorio.renovarTentativa(pagamento.getId(), pagamento.getIdExterno(), UUID.randomUUID())
        );
        return Optional.empty();
    }

    private Optional<PagamentoDTO> criarNoGateway(Pagamento pagamento) {
        Instant agora = Instant.now();
        int ocupada = transactionTemplate.execute(status -> repositorio.ocuparTentativa(
            pagamento.getId(), pagamento.getChaveIdempotencia(), agora, agora.minus(JANELA_TENTATIVA)
        ));
        if (ocupada == 0) {
            // Outra chamada ocupou, concluiu ou trocou de tentativa antes: a próxima volta decide
            return Optional.empty();
        }

        // NUNCA chamamos o serviço externo dentro de uma transação — convenção de ReservasService.
        // Falha ambígua (5xx, timeout) só libera a janela: a próxima chamada repete a mesma chave.
        CriarTransacaoResponse resposta;
        try {
            resposta = servicoExterno.criar(METODO_PLACEHOLDER, VALOR_PLACEHOLDER, pagamento.getChaveIdempotencia());
        } catch (HttpClientErrorException e) {
            trocarChave(pagamento);
            throw new BusinessException("Gateway rejeitou a criação do pagamento");
        } catch (RuntimeException e) {
            liberarTentativa(pagamento);
            throw e;
        }

        if (STATUS_EXPIRADO_NO_GATEWAY.equals(resposta.status())) {
            // Venceu lá antes da URL chegar aqui (ex.: falha ambígua retentada tarde) — expirada no
            // gateway não encerra o pagamento da sessão: a próxima volta abre tentativa nova.
            trocarChave(pagamento);
            return Optional.empty();
        }

        if (resposta.urlPagamento() == null || resposta.vencimento() == null) {
            liberarTentativa(pagamento);
            throw new IllegalStateException("Gateway não devolveu URL e vencimento do pagamento: " + pagamento.getId());
        }

        int linhas = transactionTemplate.execute(status -> repositorio.registrarUrl(
            pagamento.getId(), pagamento.getChaveIdempotencia(), resposta.idTransacao(), resposta.urlPagamento(),
            resposta.vencimento()
        ));

        if (linhas == 0) {
            // Chamada concorrente registrou antes (mesma chave, mesma transação) ou trocou de tentativa.
            Pagamento atual = repositorio.findById(pagamento.getId()).orElseThrow();
            if (atual.getStatus() != StatusPagamento.AGUARDANDO_PAGAMENTO) {
                throw new IllegalStateException("Tentativa de pagamento trocada durante a criação: " + pagamento.getId());
            }
            return Optional.of(PagamentoDTO.de(atual));
        }

        // Link recém-obtido vai direto, sem passar pela decisão: renovar, se precisar, fica pra próxima chamada
        return Optional.of(new PagamentoDTO(
            pagamento.getId(), StatusPagamento.AGUARDANDO_PAGAMENTO, resposta.urlPagamento(), resposta.vencimento()
        ));
    }

    private void trocarChave(Pagamento pagamento) {
        transactionTemplate.execute(status ->
            repositorio.trocarChave(pagamento.getId(), pagamento.getChaveIdempotencia(), UUID.randomUUID())
        );
    }

    private void liberarTentativa(Pagamento pagamento) {
        transactionTemplate.execute(status -> repositorio.liberarTentativa(pagamento.getId(), pagamento.getChaveIdempotencia()));
    }

}
