package com.derso.arquitetura.reservasinterno;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.reservasinterno.ReservasExternoService.Cancelamento;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Confirmacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Criacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Desconfirmacao;
import com.derso.arquitetura.webbase.http.ChamadaHttp;

// Tradução sem HTTP, só o que o integrado não alcança (ambígua, recusa não prevista) e o 404 de cada
// operação — o contrato real fica em ReservasExternoServiceIntegrationTest
class ReservasExternoServiceTraducaoTest {

    private static final UUID ID = UUID.randomUUID();

    @Test
    void notFoundTemUmSignificadoPorOperacao() {
        assertInstanceOf(Confirmacao.NaoConfirmavel.class, ReservasExternoService.traduzirConfirmacao(ID, recusa(HttpStatus.NOT_FOUND)));
        assertInstanceOf(Desconfirmacao.JaNaoConfirmada.class, ReservasExternoService.traduzirDesconfirmacao(ID, recusa(HttpStatus.NOT_FOUND)));
        assertInstanceOf(Cancelamento.NaoCancelavel.class, ReservasExternoService.traduzirCancelamento(ID, recusa(HttpStatus.NOT_FOUND)));
    }

    @Test
    void recusaNaoPrevistaFalhaAlto() {
        assertThrows(IllegalStateException.class, () -> ReservasExternoService.traduzirCriacao(recusa(HttpStatus.BAD_REQUEST)));
        assertThrows(IllegalStateException.class, () -> ReservasExternoService.traduzirConfirmacao(ID, recusa(HttpStatus.UNAUTHORIZED)));
        assertThrows(IllegalStateException.class, () -> ReservasExternoService.traduzirDesconfirmacao(ID, recusa(HttpStatus.CONFLICT)));
        assertThrows(IllegalStateException.class, () -> ReservasExternoService.traduzirCancelamento(ID, recusa(HttpStatus.CONFLICT)));
    }

    @Test
    void semRespostaEAmbigua() {
        assertInstanceOf(Criacao.Ambigua.class, ReservasExternoService.traduzirCriacao(ambigua()));
        assertInstanceOf(Confirmacao.Ambigua.class, ReservasExternoService.traduzirConfirmacao(ID, ambigua()));
        assertInstanceOf(Desconfirmacao.Ambigua.class, ReservasExternoService.traduzirDesconfirmacao(ID, ambigua()));
        assertInstanceOf(Cancelamento.Ambigua.class, ReservasExternoService.traduzirCancelamento(ID, ambigua()));
    }

    private static <T> ChamadaHttp<T> recusa(HttpStatus status) {
        return new ChamadaHttp.Recusa<>(status, "");
    }

    private static <T> ChamadaHttp<T> ambigua() {
        return new ChamadaHttp.Ambigua<>(new ResourceAccessException("Read timed out"));
    }

}
