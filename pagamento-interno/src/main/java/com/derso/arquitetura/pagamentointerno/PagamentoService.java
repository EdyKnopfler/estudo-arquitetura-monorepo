package com.derso.arquitetura.pagamentointerno;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Cancelamento;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Consulta;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Criacao;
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

    // Link a menos disso do vencimento do gateway é renovado, em vez de entregue
    private static final Duration MARGEM_RENOVACAO = Duration.ofMinutes(3);

    // O máximo que uma chamada ao gateway dura (PagamentoExternoService usa TimeoutHttp.padrao):
    // depois disso, a chamada em voo é dada como morta (ex.: processo caiu)
    private static final Duration JANELA_TENTATIVA = TimeoutHttp.CONEXAO.plus(TimeoutHttp.LEITURA);

    // Caminho mais longo sem concorrência: 2 passos (renovar, ou criar com a chave antiga expirada; depois criar).
    // A folga cobre voltas causadas por chamada concorrente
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

        // Expirada no gateway só é legítima pra chave que já existia antes desta chamada
        UUID chaveInicial = pagamento.getChaveIdempotencia();

        // Cada passo muda a linha (ou não, se outra chamada mudou antes); a volta seguinte relê e decide de novo
        for (int i = 0; i < MAX_PASSOS; i++) {
            Passo passo = decidir(pagamento.getStatus(), pagamento.getVencimento(), pagamento.getTentativaEm(), Instant.now());
            Optional<PagamentoDTO> resposta = switch (passo) {
                case ENTREGAR -> Optional.of(PagamentoDTO.de(pagamento));
                case AGUARDAR -> Optional.of(new PagamentoDTO(pagamento.getId(), StatusPagamento.CRIANDO, null, null));
                case RENOVAR -> renovar(pagamento);
                case CRIAR_NO_GATEWAY -> criarNoGateway(pagamento, chaveInicial);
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
        switch (servicoExterno.cancelar(pagamento.getIdExterno())) {
            case Cancelamento.Encerrada e -> { }
            // Gateway recusa cancelar transação paga; a consulta confirma. Só responde — a linha
            // não muda, quem fecha o estado é o webhook (docs/purchase-flow-design.md#pagamento-da-sessão-tentativa-trocável)
            case Cancelamento.NaoCancelavel n -> {
                return Optional.of(confirmarPago(pagamento));
            }
            case Cancelamento.Ambigua a -> throw a.causa();
        }

        // Sem linha afetada, uma chamada concorrente já renovou: a próxima volta segue do estado que ela deixou
        transactionTemplate.execute(status ->
            repositorio.renovarTentativa(pagamento.getId(), pagamento.getIdExterno(), UUID.randomUUID())
        );
        return Optional.empty();
    }

    private PagamentoDTO confirmarPago(Pagamento pagamento) {
        return switch (servicoExterno.consultar(pagamento.getIdExterno())) {
            case Consulta.Paga p -> new PagamentoDTO(pagamento.getId(), StatusPagamento.PAGO, null, null);
            case Consulta.NaoPaga n ->
                throw new IllegalStateException("Cancelamento recusado sem pagamento para " + pagamento.getId() + ": " + n.status());
            case Consulta.Ambigua a -> throw a.causa();
        };
    }

    private Optional<PagamentoDTO> criarNoGateway(Pagamento pagamento, UUID chaveInicial) {
        Instant agora = Instant.now();
        int ocupada = transactionTemplate.execute(status -> repositorio.ocuparTentativa(
            pagamento.getId(), pagamento.getChaveIdempotencia(), agora, agora.minus(JANELA_TENTATIVA)
        ));
        if (ocupada == 0) {
            // Outra chamada ocupou, concluiu ou trocou de tentativa antes: a próxima volta decide
            return Optional.empty();
        }

        // NUNCA chamamos o serviço externo dentro de uma transação — convenção de ReservasService.
        Criacao criacao;
        try {
            criacao = servicoExterno.criar(METODO_PLACEHOLDER, VALOR_PLACEHOLDER, pagamento.getChaveIdempotencia());
        } catch (RuntimeException e) {
            // Imprevisto falha alto sem prender a janela: a próxima chamada repete a mesma chave
            liberarTentativa(pagamento);
            throw e;
        }

        return switch (criacao) {
            case Criacao.Criada criada -> Optional.of(registrarUrl(pagamento, criada));
            // Venceu lá antes da URL chegar aqui (ex.: falha ambígua retentada tarde) — expirada no
            // gateway não encerra o pagamento da sessão: a próxima volta abre tentativa nova.
            case Criacao.Expirada e -> {
                if (!pagamento.getChaveIdempotencia().equals(chaveInicial)) {
                    // Chave criada nesta chamada (troca ou renovação) não tem como já ter vencido lá
                    liberarTentativa(pagamento);
                    throw new IllegalStateException("Gateway devolveu transação expirada para chave nova: " + pagamento.getId());
                }
                trocarChave(pagamento);
                yield Optional.empty();
            }
            case Criacao.Recusada r -> {
                trocarChave(pagamento);
                throw new BusinessException("Gateway rejeitou a criação do pagamento");
            }
            // Só libera a janela: a próxima chamada repete a mesma chave
            case Criacao.Ambigua a -> {
                liberarTentativa(pagamento);
                throw a.causa();
            }
        };
    }

    private PagamentoDTO registrarUrl(Pagamento pagamento, Criacao.Criada criada) {
        int linhas = transactionTemplate.execute(status -> repositorio.registrarUrl(
            pagamento.getId(), pagamento.getChaveIdempotencia(), criada.idTransacao(), criada.urlPagamento(),
            criada.vencimento()
        ));

        if (linhas == 0) {
            // Chamada concorrente registrou antes (mesma chave, mesma transação) ou trocou de tentativa.
            Pagamento atual = repositorio.findById(pagamento.getId()).orElseThrow();
            if (atual.getStatus() != StatusPagamento.AGUARDANDO_PAGAMENTO) {
                throw new IllegalStateException("Tentativa de pagamento trocada durante a criação: " + pagamento.getId());
            }
            return PagamentoDTO.de(atual);
        }

        // Link recém-obtido vai direto, sem passar pela decisão: renovar, se precisar, fica pra próxima chamada
        return new PagamentoDTO(pagamento.getId(), StatusPagamento.AGUARDANDO_PAGAMENTO, criada.urlPagamento(), criada.vencimento());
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
