package com.derso.arquitetura.webbase.http;

import java.util.function.Supplier;

import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

// Desfecho de uma chamada a outro serviço: resposta, recusa definitiva (4xx) ou ambígua (5xx, timeout,
// rede — não dá pra saber se aconteceu lá). Cada cliente traduz isso no tipo fechado da sua operação —
// docs/state-handling.md#resultado-de-chamada-a-outro-serviço-tipo-fechado
public sealed interface ChamadaHttp<T> {

    record Resposta<T>(T corpo) implements ChamadaHttp<T> {}

    record Recusa<T>(HttpStatusCode status, String corpo) implements ChamadaHttp<T> {}

    record Ambigua<T>(RestClientException causa) implements ChamadaHttp<T> {}

    static <T> ChamadaHttp<T> executar(Supplier<T> chamada) {
        try {
            return new Resposta<>(chamada.get());
        } catch (HttpClientErrorException e) {
            return new Recusa<>(e.getStatusCode(), e.getResponseBodyAsString());
        } catch (RestClientException e) {
            return new Ambigua<>(e);
        }
    }

    // Recusa que o cliente da operação não conhece: buraco, falha alto
    static IllegalStateException recusaNaoTratada(String operacao, Recusa<?> recusa) {
        return new IllegalStateException("Recusa não tratada em " + operacao + ": " + recusa.status() + " " + recusa.corpo());
    }

}
