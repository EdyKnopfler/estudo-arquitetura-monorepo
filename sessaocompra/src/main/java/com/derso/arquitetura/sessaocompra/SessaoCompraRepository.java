package com.derso.arquitetura.sessaocompra;

import static com.derso.arquitetura.sessaocompra.entity.TransicaoSessaoCompra.*;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.derso.arquitetura.sessaocompra.dto.CancelamentoDTO;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompra;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompraStatus;
import com.derso.arquitetura.sessaocompra.entity.TransicaoSessaoCompra;

public interface SessaoCompraRepository extends JpaRepository<SessaoCompra, UUID> {

    boolean existsByIdAndIdCustomer(UUID id, UUID idCustomer);

    // Transição só de status. As que mexem em outros campos têm query própria, com as origens da
    // mesma tabela — docs/state-handling.md
    @Modifying
    @Transactional
    @Query("""
        UPDATE SessaoCompra s
        SET s.status = :destino
        WHERE s.id = :idSessao
            AND s.status IN :origens
    """)
    int transicionar(
        @Param("idSessao") UUID id,
        @Param("origens") Set<SessaoCompraStatus> origens,
        @Param("destino") SessaoCompraStatus destino
    );

    default int transicionar(UUID id, TransicaoSessaoCompra transicao) {
        return transicionar(id, transicao.origens(), transicao.destino());
    }

    @Modifying
    @Query("""
        UPDATE SessaoCompra s
        SET s.idReservaHotel = :idReservaHotel
        WHERE s.id = :idSessao
            AND s.status IN :origens
    """)
    int atualizarHotel(
        @Param("idSessao") UUID idSessao,
        @Param("idReservaHotel") UUID idReservaHotel,
        @Param("origens") Set<SessaoCompraStatus> origens
    );

    default int atualizarHotel(UUID idSessao, UUID idReservaHotel) {
        return atualizarHotel(idSessao, idReservaHotel, ESCOLHER_ITEM.origens());
    }

    @Modifying
    @Query("""
        UPDATE SessaoCompra s
        SET s.idReservaVooIda = :idReservaVooIda
        WHERE s.id = :idSessao
            AND s.status IN :origens
    """)
    int atualizarVooIda(
        @Param("idSessao") UUID idSessao,
        @Param("idReservaVooIda") UUID idReservaVooIda,
        @Param("origens") Set<SessaoCompraStatus> origens
    );

    default int atualizarVooIda(UUID idSessao, UUID idReservaVooIda) {
        return atualizarVooIda(idSessao, idReservaVooIda, ESCOLHER_ITEM.origens());
    }

    @Modifying
    @Query("""
        UPDATE SessaoCompra s
        SET s.idReservaVooVolta = :idReservaVooVolta
        WHERE s.id = :idSessao
            AND s.status IN :origens
    """)
    int atualizarVooVolta(
        @Param("idSessao") UUID idSessao,
        @Param("idReservaVooVolta") UUID idReservaVooVolta,
        @Param("origens") Set<SessaoCompraStatus> origens
    );

    default int atualizarVooVolta(UUID idSessao, UUID idReservaVooVolta) {
        return atualizarVooVolta(idSessao, idReservaVooVolta, ESCOLHER_ITEM.origens());
    }

    // CRIANDO_PAGAMENTO = ainda sem URL; falha na criação deixa aqui até o front retentar.
    // Vira EFETUANDO_PAGAMENTO quando pagamento-interno devolve a URL (CONFIRMAR_CRIACAO_PAGAMENTO).
    @Modifying
    @Query("""
        UPDATE SessaoCompra s
        SET s.status = :destino
        WHERE s.id = :idSessao
            AND s.status IN :origens
            AND s.idReservaVooIda IS NOT NULL
            AND s.idReservaHotel IS NOT NULL
            AND s.idReservaVooVolta IS NOT NULL
    """)
    int iniciarPagamento(
        @Param("idSessao") UUID id,
        @Param("origens") Set<SessaoCompraStatus> origens,
        @Param("destino") SessaoCompraStatus destino
    );

    default int iniciarPagamento(UUID id) {
        return iniciarPagamento(id, INICIAR_PAGAMENTO.origens(), INICIAR_PAGAMENTO.destino());
    }

    // Fim da compensação da SAGA: estornado, a sessão volta pro pedido com as pré-reservas
    @Modifying
    @Transactional
    @Query("""
        UPDATE SessaoCompra s
        SET
            s.status = :destino,
            s.prazoIniciada = :prazo
        WHERE s.id = :idSessao
            AND s.status IN :origens
    """)
    int voltarAoPedido(
        @Param("idSessao") UUID id,
        @Param("prazo") Instant prazo,
        @Param("origens") Set<SessaoCompraStatus> origens,
        @Param("destino") SessaoCompraStatus destino
    );

    default int voltarAoPedido(UUID id, Instant prazo) {
        return voltarAoPedido(id, prazo, VOLTAR_AO_PEDIDO.origens(), VOLTAR_AO_PEDIDO.destino());
    }

    // INICIADA tem prazo próprio (prazo_iniciada)
    @Modifying
    @Transactional
    @Query(
        nativeQuery = true,
        value = """
            UPDATE sessao_compra
            SET status = :destino
            WHERE id IN (
                SELECT id
                FROM sessao_compra
                WHERE status IN (:origens)
                AND prazo_iniciada < :agora
                ORDER BY prazo_iniciada
                LIMIT :batchSize
                FOR UPDATE SKIP LOCKED
            )
            RETURNING
                id,
                id_reserva_voo_ida AS idReservaVooIda,
                id_reserva_hotel AS idReservaHotel,
                id_reserva_voo_volta AS idReservaVooVolta;
        """
    )
    List<CancelamentoDTO> marcarIniciadasVencidasComoCancelando(
        @Param("batchSize") int tamanhoLote,
        @Param("agora") Instant agora,
        @Param("origens") List<String> origens,
        @Param("destino") String destino
    );

    default List<CancelamentoDTO> marcarIniciadasVencidasComoCancelando(int tamanhoLote, Instant agora) {
        return marcarIniciadasVencidasComoCancelando(
            tamanhoLote, agora, CANCELAR_INICIADA_VENCIDA.origensComoTexto(), CANCELAR_INICIADA_VENCIDA.destino().name()
        );
    }

    // Sessão largada com pagamento em criação/criado: conta do início (start_time)
    @Modifying
    @Transactional
    @Query(
        nativeQuery = true,
        value = """
            UPDATE sessao_compra
            SET status = :destino
            WHERE id IN (
                SELECT id
                FROM sessao_compra
                WHERE status IN (:origens)
                AND start_time < :horaRef
                ORDER BY start_time
                LIMIT :batchSize
                FOR UPDATE SKIP LOCKED
            )
            RETURNING
                id,
                id_reserva_voo_ida AS idReservaVooIda,
                id_reserva_hotel AS idReservaHotel,
                id_reserva_voo_volta AS idReservaVooVolta;
        """
    )
    List<CancelamentoDTO> marcarLargadasComoCancelando(
        @Param("batchSize") int tamanhoLote,
        @Param("horaRef") Instant horaRef,
        @Param("origens") List<String> origens,
        @Param("destino") String destino
    );

    default List<CancelamentoDTO> marcarLargadasComoCancelando(int tamanhoLote, Instant horaRef) {
        return marcarLargadasComoCancelando(
            tamanhoLote, horaRef, CANCELAR_LARGADA.origensComoTexto(), CANCELAR_LARGADA.destino().name()
        );
    }

}
