package com.derso.arquitetura.reservasinterno;

import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.derso.arquitetura.reservasinterno.entity.Reserva;
import com.derso.arquitetura.reservasinterno.entity.StatusReserva;
import com.derso.arquitetura.reservasinterno.entity.TransicaoReserva;

public interface ReservasRepository extends JpaRepository<Reserva, UUID> {

    // Status de origem/destino de cada operação: TransicaoReserva — docs/state-handling.md
    @Modifying
    @Transactional
    @Query("""
        UPDATE Reserva r
        SET r.status = :destino
        WHERE r.id = :id
            AND r.status IN :origens
    """)
    int transicionar(
        @Param("id") UUID id,
        @Param("origens") Set<StatusReserva> origens,
        @Param("destino") StatusReserva destino
    );

    default int transicionar(UUID id, TransicaoReserva transicao) {
        return transicionar(id, transicao.origens(), transicao.destino());
    }

}
