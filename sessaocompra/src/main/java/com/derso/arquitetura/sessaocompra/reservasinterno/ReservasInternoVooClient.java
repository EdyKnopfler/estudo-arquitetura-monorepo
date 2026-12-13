package com.derso.arquitetura.sessaocompra.reservasinterno;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ReservasInternoVooClient extends ReservasInternoClient {

    public ReservasInternoVooClient(
        @Value("${reservas-interno-voo.url}") String urlServico,
        @Value("${reservas-interno-voo.client-id}") String clientId,
        @Value("${reservas-interno-voo.client-secret}") String clientSecret
    ) {
        super(urlServico, clientId, clientSecret);
    }

}
