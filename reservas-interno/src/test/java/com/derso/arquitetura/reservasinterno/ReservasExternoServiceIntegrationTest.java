package com.derso.arquitetura.reservasinterno;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.derso.arquitetura.reservasinterno.ReservasExternoService.Cancelamento;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Confirmacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Criacao;
import com.derso.arquitetura.reservasinterno.ReservasExternoService.Desconfirmacao;
import com.derso.arquitetura.webbase.teste.CredenciaisDev;
import com.derso.arquitetura.webbase.teste.ServicoEmContainer;

// Contrato HTTP real com reservas-externo em container (ServicoEmContainer). Chaos desligado
// via SIMULACAO_RESULTADO (a requisição parte do ReservasExternoService, não do teste). Confere a
// tradução de cada resposta HTTP no tipo fechado da operação. Integrado: só roda com -Pintegrado.
@Tag("integrado")
class ReservasExternoServiceIntegrationTest {

    private static final int PORTA = 8082;

    private static Network network;
    private static PostgreSQLContainer postgres;
    private static GenericContainer<?> reservasExterno;
    private static ReservasExternoService servico;

    @BeforeAll
    static void subirReservasExterno() {
        network = Network.newNetwork();

        postgres = new PostgreSQLContainer("postgres:18.1")
            .withDatabaseName("externo_hotel")
            .withUsername("app")
            .withPassword("app")
            .withNetwork(network)
            .withNetworkAliases("db");
        postgres.start();

        reservasExterno = ServicoEmContainer.de("reservas-externo")
            .withNetwork(network)
            .withExposedPorts(PORTA)
            .withEnv("SPRING_PROFILES_ACTIVE", "hotel,test")
            .withEnv("SIMULACAO_RESULTADO", "SUCESSO")
            .withEnv("RESERVAS_EXTERNO_HOTEL_PORT", String.valueOf(PORTA))
            .withEnv("DB_HOST", "db")
            .withEnv("DB_PORT", "5432")
            .withEnv("DB_USER", postgres.getUsername())
            .withEnv("DB_PASSWORD", postgres.getPassword())
            .withEnv("RESERVAS_EXTERNO_HOTEL_ID", CredenciaisDev.de("RESERVAS_EXTERNO_HOTEL_ID"))
            .withEnv("RESERVAS_EXTERNO_HOTEL_SECRET", CredenciaisDev.de("RESERVAS_EXTERNO_HOTEL_SECRET"))
            .waitingFor(Wait.forLogMessage(".*Started ReservasExternoApplication.*\\n", 1)
                .withStartupTimeout(Duration.ofMinutes(3)));
        reservasExterno.start();

        servico = new ReservasExternoService(
            "http://" + reservasExterno.getHost() + ":" + reservasExterno.getMappedPort(PORTA),
            CredenciaisDev.de("RESERVAS_EXTERNO_HOTEL_ID"), CredenciaisDev.de("RESERVAS_EXTERNO_HOTEL_SECRET"));
    }

    @AfterAll
    static void pararContainers() {
        if (reservasExterno != null) {
            reservasExterno.stop();
        }
        if (postgres != null) {
            postgres.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    private static UUID criar() {
        return assertInstanceOf(Criacao.Criada.class, servico.criar(UUID.randomUUID())).idExterno();
    }

    @Test
    void criarEConfirmarDentroDoPrazo() {
        UUID idExterno = criar();

        assertNotNull(idExterno);
        assertInstanceOf(Confirmacao.Confirmada.class, servico.confirmar(idExterno));
    }

    @Test
    void confirmarDuasVezesDevolve404NaSegunda() {
        UUID idExterno = criar();
        servico.confirmar(idExterno);

        assertInstanceOf(Confirmacao.NaoConfirmavel.class, servico.confirmar(idExterno));
    }

    @Test
    void confirmarInexistenteDevolve404() {
        assertInstanceOf(Confirmacao.NaoConfirmavel.class, servico.confirmar(UUID.randomUUID()));
    }

    @Test
    void desconfirmarConfirmadaPermiteConfirmarDeNovo() {
        UUID idExterno = criar();
        servico.confirmar(idExterno);

        assertInstanceOf(Desconfirmacao.Desconfirmada.class, servico.desconfirmar(idExterno));
        assertInstanceOf(Confirmacao.Confirmada.class, servico.confirmar(idExterno));
    }

    @Test
    void desconfirmarNaoConfirmadaDevolve404() {
        UUID idExterno = criar();

        assertInstanceOf(Desconfirmacao.JaNaoConfirmada.class, servico.desconfirmar(idExterno));
    }

    @Test
    void cancelarNaoConfirmadaFunciona() {
        UUID idExterno = criar();

        assertInstanceOf(Cancelamento.Cancelada.class, servico.cancelar(idExterno));
    }

    @Test
    void cancelarConfirmadaDevolve404() {
        UUID idExterno = criar();
        servico.confirmar(idExterno);

        assertInstanceOf(Cancelamento.NaoCancelavel.class, servico.cancelar(idExterno));
    }

}
