package com.derso.arquitetura.sessaocompra.reservasinterno;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ReservasInternoHotelClient extends ReservasInternoClient {

    public ReservasInternoHotelClient(
        @Value("${reservas-interno-hotel.url}") String urlServico,
        @Value("${reservas-interno-hotel.client-id}") String clientId,
        @Value("${reservas-interno-hotel.client-secret}") String clientSecret
    ) {
        super(urlServico, clientId, clientSecret);
    }

}
