package com.derso.arquitetura.reservasinterno;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.derso.arquitetura.reservasinterno.ReservasExternoService.Cancelamento;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Criacao;
import com.derso.arquitetura.reservasinterno.dto.ReservaDTO;
import com.derso.arquitetura.reservasinterno.entity.Reserva;

import jakarta.persistence.EntityNotFoundException;

@Service
public class ReservasService {

    private static final Logger log = LoggerFactory.getLogger(ReservasService.class);

    private final TransactionTemplate transactionTemplate;
    private final ReservasRepository repositorio;
    private final ReservasExternoService servicoExterno;

    public ReservasService(
        PlatformTransactionManager transactionManager,
        ReservasRepository repositorio,
        ReservasExternoService servicoExterno
    ) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.repositorio = repositorio;
        this.servicoExterno = servicoExterno;
    }

    public ReservaDTO criarReserva(UUID idCliente) {

        // NUNCA chamamos o serviço externo dentro de uma transação

        UUID idExterno = criarNoExterno(idCliente);

        return transactionTemplate.execute(status -> {
            Reserva novaReserva = new Reserva(null, idExterno);
            repositorio.save(novaReserva);
            return new ReservaDTO(novaReserva.getId());
        });
    }

    // Adquire antes de liberar; liberação é melhor esforço. Ver docs/purchase-flow-design.md.
    public ReservaDTO trocarReserva(UUID idReservaAntiga, UUID idCliente) {
        Reserva reservaAntiga = repositorio.findById(idReservaAntiga)
            .orElseThrow(() -> new EntityNotFoundException("Reserva não encontrada: " + idReservaAntiga));

        UUID idExternoNovo = criarNoExterno(idCliente);

        Reserva novaReserva = transactionTemplate.execute(status -> {
            Reserva reserva = new Reserva(null, idExternoNovo);
            repositorio.save(reserva);
            return reserva;
        });

        liberarMelhorEsforco(reservaAntiga);

        return new ReservaDTO(novaReserva.getId());
    }

    // Já apagada (retentativa depois de sucesso) não é erro. Falha do externo propaga: quem chama registra.
    public void cancelarReserva(UUID id) {
        repositorio.findById(id).ifPresent(reserva -> {
            switch (servicoExterno.cancelar(reserva.getIdExterno())) {
                case Cancelamento.Cancelada c -> repositorio.delete(reserva);
                // O 404 não diz se expirou (já liberada) ou se foi confirmada
                case Cancelamento.NaoCancelavel n ->
                    throw new IllegalStateException("Reserva " + id + " não cancelável no externo (expirada ou confirmada)");
                case Cancelamento.Ambigua a -> throw a.causa();
            }
        });
    }

    // Falha ambígua propaga: quem chama (sessaocompra) retenta
    private UUID criarNoExterno(UUID idCliente) {
        return switch (servicoExterno.criar(idCliente)) {
            case Criacao.Criada c -> c.idExterno();
            case Criacao.Ambigua a -> throw a.causa();
        };
    }

    private void liberarMelhorEsforco(Reserva reservaAntiga) {
        try {
            switch (servicoExterno.cancelar(reservaAntiga.getIdExterno())) {
                case Cancelamento.Cancelada c -> repositorio.delete(reservaAntiga);
                case Cancelamento.NaoCancelavel n -> log.warn(
                    "Pré-reserva antiga {} (idExterno {}) não cancelável no externo — expirada ou confirmada",
                    reservaAntiga.getId(), reservaAntiga.getIdExterno());
                case Cancelamento.Ambigua a -> log.warn(
                    "Falha ao liberar pré-reserva antiga {} (idExterno {}) — segue órfã até o timeout do serviço externo",
                    reservaAntiga.getId(), reservaAntiga.getIdExterno(), a.causa());
            }
        } catch (RuntimeException e) {
            log.warn("Falha ao liberar pré-reserva antiga {} (idExterno {})", reservaAntiga.getId(), reservaAntiga.getIdExterno(), e);
        }
    }

}
