package com.derso.arquitetura.webbase.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class ChamadaHttpTest {

    @Test
    void sucessoEResposta() {
        var chamada = assertInstanceOf(ChamadaHttp.Resposta.class, ChamadaHttp.executar(() -> "corpo"));
        assertEquals("corpo", chamada.corpo());
    }

    @Test
    void quatrocentosERecusaDefinitiva() {
        var chamada = assertInstanceOf(ChamadaHttp.Recusa.class, ChamadaHttp.executar(() -> {
            throw HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], null);
        }));
        assertEquals(HttpStatus.NOT_FOUND, chamada.status());
    }

    @Test
    void quinhentosEAmbigua() {
        assertInstanceOf(ChamadaHttp.Ambigua.class, ChamadaHttp.executar(() -> {
            throw HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "Erro", HttpHeaders.EMPTY, new byte[0], null);
        }));
    }

    @Test
    void timeoutEAmbigua() {
        assertInstanceOf(ChamadaHttp.Ambigua.class, ChamadaHttp.executar(() -> {
            throw new ResourceAccessException("Read timed out");
        }));
    }

}
