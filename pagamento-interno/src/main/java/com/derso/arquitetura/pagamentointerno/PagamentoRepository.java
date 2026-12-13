package com.derso.arquitetura.pagamentointerno;

import static com.derso.arquitetura.pagamentointerno.entity.TransicaoPagamento.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.derso.arquitetura.pagamentointerno.entity.Pagamento;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;

public interface PagamentoRepository extends JpaRepository<Pagamento, UUID> {

    Optional<Pagamento> findByIdSessaoCompra(UUID idSessaoCompra);

    Optional<Pagamento> findByIdExterno(UUID idExterno);

    // ON CONFLICT: duas chamadas simultâneas pra mesma sessão — a segunda só lê a linha da primeira
    @Modifying
    @Query(nativeQuery = true, value = """
        INSERT INTO pagamentos (id, id_sessao_compra, id_reserva_hotel, id_reserva_voo_ida, id_reserva_voo_volta,
                                status, chave_idempotencia)
        VALUES (:id, :idSessaoCompra, :idReservaHotel, :idReservaVooIda, :idReservaVooVolta,
                'CRIANDO', :chave)
        ON CONFLICT (id_sessao_compra) DO NOTHING
    """)
    int criarSeNaoExistir(
        @Param("id") UUID id,
        @Param("idSessaoCompra") UUID idSessaoCompra,
        @Param("idReservaHotel") UUID idReservaHotel,
        @Param("idReservaVooIda") UUID idReservaVooIda,
        @Param("idReservaVooVolta") UUID idReservaVooVolta,
        @Param("chave") UUID chave
    );

    // Guardas por chave: chamada concorrente que já trocou de tentativa não é sobrescrita.
    // Status de origem/destino de cada operação: TransicaoPagamento — docs/state-handling.md
    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET
            p.status = :destino,
            p.idExterno = :idExterno,
            p.urlPagamento = :urlPagamento,
            p.vencimento = :vencimento,
            p.tentativaEm = null
        WHERE p.id = :id
            AND p.chaveIdempotencia = :chave
            AND p.status IN :origens
    """)
    int registrarUrl(
        @Param("id") UUID id,
        @Param("chave") UUID chave,
        @Param("idExterno") UUID idExterno,
        @Param("urlPagamento") String urlPagamento,
        @Param("vencimento") Instant vencimento,
        @Param("origens") Set<StatusPagamento> origens,
        @Param("destino") StatusPagamento destino
    );

    default int registrarUrl(UUID id, UUID chave, UUID idExterno, String urlPagamento, Instant vencimento) {
        return registrarUrl(id, chave, idExterno, urlPagamento, vencimento, REGISTRAR_URL.origens(), REGISTRAR_URL.destino());
    }

    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET
            p.chaveIdempotencia = :novaChave,
            p.tentativaEm = null
        WHERE p.id = :id
            AND p.chaveIdempotencia = :chaveAtual
            AND p.status IN :origens
    """)
    int trocarChave(
        @Param("id") UUID id,
        @Param("chaveAtual") UUID chaveAtual,
        @Param("novaChave") UUID novaChave,
        @Param("origens") Set<StatusPagamento> origens
    );

    default int trocarChave(UUID id, UUID chaveAtual, UUID novaChave) {
        return trocarChave(id, chaveAtual, novaChave, TROCAR_CHAVE.origens());
    }

    // Uma chamada ao gateway por vez: ocupa se não há outra em voo dentro da janela
    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET p.tentativaEm = :agora
        WHERE p.id = :id
            AND p.chaveIdempotencia = :chave
            AND p.status IN :origens
            AND (p.tentativaEm IS NULL OR p.tentativaEm < :limite)
    """)
    int ocuparTentativa(
        @Param("id") UUID id,
        @Param("chave") UUID chave,
        @Param("agora") Instant agora,
        @Param("limite") Instant limite,
        @Param("origens") Set<StatusPagamento> origens
    );

    default int ocuparTentativa(UUID id, UUID chave, Instant agora, Instant limite) {
        return ocuparTentativa(id, chave, agora, limite, OCUPAR_TENTATIVA.origens());
    }

    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET p.tentativaEm = null
        WHERE p.id = :id
            AND p.chaveIdempotencia = :chave
            AND p.status IN :origens
    """)
    int liberarTentativa(
        @Param("id") UUID id,
        @Param("chave") UUID chave,
        @Param("origens") Set<StatusPagamento> origens
    );

    default int liberarTentativa(UUID id, UUID chave) {
        return liberarTentativa(id, chave, LIBERAR_TENTATIVA.origens());
    }

    // Volta a linha pra tentativa nova (chave nova, sem transação no gateway). Guarda por id_externo:
    // renovação concorrente troca uma vez só. Usada por RENOVAR_TENTATIVA e REABRIR_APOS_ESTORNO.
    @Modifying
    @Transactional
    @Query("""
        UPDATE Pagamento p
        SET
            p.status = :destino,
            p.chaveIdempotencia = :novaChave,
            p.idExterno = null,
            p.urlPagamento = null,
            p.vencimento = null,
            p.tentativaEm = null
        WHERE p.id = :id
            AND p.idExterno = :idExterno
            AND p.status IN :origens
    """)
    int abrirTentativaNova(
        @Param("id") UUID id,
        @Param("idExterno") UUID idExterno,
        @Param("novaChave") UUID novaChave,
        @Param("origens") Set<StatusPagamento> origens,
        @Param("destino") StatusPagamento destino
    );

    // Só depois de cancelada/vencida no gateway
    default int renovarTentativa(UUID id, UUID idExterno, UUID novaChave) {
        return abrirTentativaNova(id, idExterno, novaChave, RENOVAR_TENTATIVA.origens(), RENOVAR_TENTATIVA.destino());
    }

    // Estorno confirmado no gateway: a sessão volta pro pedido, então a linha volta pra tentativa nova
    // — ESTORNADO só existe lá, no registro do gateway
    default int reabrirAposEstorno(UUID id, UUID idExterno, UUID novaChave) {
        return abrirTentativaNova(id, idExterno, novaChave, REABRIR_APOS_ESTORNO.origens(), REABRIR_APOS_ESTORNO.destino());
    }

    // Webhook pago: grava as intenções já ocupadas por ele. Sem linha afetada, webhook repetido
    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET
            p.status = :destino,
            p.sessaoPendente = true,
            p.filaPendente = true,
            p.intencoesOcupadasEm = :agora
        WHERE p.id = :id
            AND p.idExterno = :idExterno
            AND p.status IN :origens
    """)
    int registrarPago(
        @Param("id") UUID id,
        @Param("idExterno") UUID idExterno,
        @Param("agora") Instant agora,
        @Param("origens") Set<StatusPagamento> origens,
        @Param("destino") StatusPagamento destino
    );

    default int registrarPago(UUID id, UUID idExterno, Instant agora) {
        return registrarPago(id, idExterno, agora, REGISTRAR_PAGO.origens(), REGISTRAR_PAGO.destino());
    }

    // Mesmo lease de ocuparTentativa: só uma execução das intenções por vez
    @Modifying
    @Query("""
        UPDATE Pagamento p
        SET p.intencoesOcupadasEm = :agora
        WHERE p.id = :id
            AND (p.sessaoPendente = true OR p.filaPendente = true)
            AND (p.intencoesOcupadasEm IS NULL OR p.intencoesOcupadasEm < :limite)
    """)
    int ocuparIntencoes(@Param("id") UUID id, @Param("agora") Instant agora, @Param("limite") Instant limite);

    @Modifying
    @Query("UPDATE Pagamento p SET p.sessaoPendente = false WHERE p.id = :id")
    int concluirIntencaoSessao(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Pagamento p SET p.filaPendente = false WHERE p.id = :id")
    int concluirIntencaoFila(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Pagamento p SET p.intencoesOcupadasEm = null WHERE p.id = :id")
    int liberarIntencoes(@Param("id") UUID id);

    @Query(nativeQuery = true, value = """
        SELECT id
        FROM pagamentos
        WHERE (sessao_pendente OR fila_pendente)
            AND (intencoes_ocupadas_em IS NULL OR intencoes_ocupadas_em < :limite)
        LIMIT :lote
    """)
    List<UUID> comIntencoesLivres(@Param("limite") Instant limite, @Param("lote") int lote);

}
