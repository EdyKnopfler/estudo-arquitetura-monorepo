package com.derso.arquitetura.pagamentointerno;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Cancelamento;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Consulta;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Criacao;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Estorno;
import com.derso.arquitetura.webbase.teste.CredenciaisDev;
import com.derso.arquitetura.webbase.teste.ServicoEmContainer;

// Contrato HTTP real com pagamento-externo em container (ServicoEmContainer). Desfecho do simulador é
// config do processo (SIMULACAO_RESULTADO), então um container por desfecho — um de cada vez.
// Integrado: só roda com -Pintegrado (docs/testing-strategy.md).
@Tag("integrado")
class PagamentoExternoServiceIntegrationTest {

    private static final int PORTA = 8086;

    private static Network network;
    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void subirBanco() {
        network = Network.newNetwork();

        postgres = new PostgreSQLContainer("postgres:18.1")
            .withDatabaseName("externo_pagamento")
            .withUsername("app")
            .withPassword("app")
            .withNetwork(network)
            .withNetworkAliases("db");
        postgres.start();
    }

    @AfterAll
    static void pararBanco() {
        if (postgres != null) {
            postgres.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    @Test
    void sucessoDevolveTransacaoPendenteComUrlEMesmaChaveDevolveAMesma() {
        try (GenericContainer<?> externo = subirPagamentoExterno("SUCESSO")) {
            UUID chave = UUID.randomUUID();

            Criacao.Criada primeira = assertInstanceOf(Criacao.Criada.class, criar(externo, chave));
            Criacao.Criada segunda = assertInstanceOf(Criacao.Criada.class, criar(externo, chave));

            assertNotNull(primeira.idTransacao());
            assertNotNull(primeira.urlPagamento());
            assertNotNull(primeira.vencimento());
            assertEquals(primeira.idTransacao(), segunda.idTransacao());
            assertEquals(1, transacoesComChave(chave));
        }
    }

    @Test
    void cancelarTransacaoPendenteDevolveCanceladaECancelarDeNovoDevolveOMesmo() {
        try (GenericContainer<?> externo = subirPagamentoExterno("SUCESSO")) {
            PagamentoExternoService servico = servico(externo);
            Criacao.Criada criada = criada(servico);

            assertInstanceOf(Cancelamento.Encerrada.class, servico.cancelar(criada.idTransacao()));
            assertInstanceOf(Cancelamento.Encerrada.class, servico.cancelar(criada.idTransacao()));
            // Encerrada cobre cancelada ou expirada: a consulta confirma que foi cancelada
            assertEquals("CANCELADO", assertInstanceOf(Consulta.NaoPaga.class, servico.consultar(criada.idTransacao())).status());
        }
    }

    // base da reconciliação na renovação: cancelar paga recusa com 409, consultar confirma
    @Test
    void cancelarTransacaoPagaDevolve409EConsultarDevolvePaga() {
        try (GenericContainer<?> externo = subirPagamentoExterno("SUCESSO")) {
            PagamentoExternoService servico = servico(externo);
            Criacao.Criada criada = criada(servico);
            // simula o usuário na tela do gateway (sem auth: a URL é a credencial); o webhook falha só no log
            RestClient.create(urlBase(externo)).post().uri("/pagar/{id}", criada.idTransacao()).retrieve().toBodilessEntity();

            assertInstanceOf(Cancelamento.NaoCancelavel.class, servico.cancelar(criada.idTransacao()));
            assertInstanceOf(Consulta.Paga.class, servico.consultar(criada.idTransacao()));
        }
    }

    // reversão da SAGA: estornar paga devolve ESTORNADO, e estornar de novo também
    @Test
    void estornarTransacaoPagaDevolveEstornadaEEstornarDeNovoDevolveOMesmo() {
        try (GenericContainer<?> externo = subirPagamentoExterno("SUCESSO")) {
            PagamentoExternoService servico = servico(externo);
            Criacao.Criada criada = criada(servico);
            RestClient.create(urlBase(externo)).post().uri("/pagar/{id}", criada.idTransacao()).retrieve().toBodilessEntity();

            assertInstanceOf(Estorno.Estornado.class, servico.estornar(criada.idTransacao()));
            assertInstanceOf(Estorno.Estornado.class, servico.estornar(criada.idTransacao()));
            assertEquals("ESTORNADO", assertInstanceOf(Consulta.NaoPaga.class, servico.consultar(criada.idTransacao())).status());
        }
    }

    @Test
    void falhaAntesDeGravarDevolve500SemTransacao() {
        try (GenericContainer<?> externo = subirPagamentoExterno("FALHA_ANTES_DE_GRAVAR")) {
            UUID chave = UUID.randomUUID();

            assertInstanceOf(Criacao.Ambigua.class, criar(externo, chave));

            assertEquals(0, transacoesComChave(chave));
        }
    }

    // a falha ambígua: o 500 esconde uma transação criada, que a mesma chave recupera
    @Test
    void falhaDepoisDeGravarDevolve500ComTransacaoCriada() {
        try (GenericContainer<?> externo = subirPagamentoExterno("FALHA_DEPOIS_DE_GRAVAR")) {
            UUID chave = UUID.randomUUID();

            assertInstanceOf(Criacao.Ambigua.class, criar(externo, chave));

            assertEquals(1, transacoesComChave(chave));
        }
    }

    private static GenericContainer<?> subirPagamentoExterno(String resultado) {
        GenericContainer<?> externo = ServicoEmContainer.de("pagamento-externo")
            .withNetwork(network)
            .withExposedPorts(PORTA)
            .withEnv("DB_HOST", "db")
            .withEnv("DB_PORT", "5432")
            .withEnv("DB_USER", postgres.getUsername())
            .withEnv("DB_PASSWORD", postgres.getPassword())
            .withEnv("PAGAMENTO_EXTERNO_ID", CredenciaisDev.de("PAGAMENTO_EXTERNO_ID"))
            .withEnv("PAGAMENTO_EXTERNO_SECRET", CredenciaisDev.de("PAGAMENTO_EXTERNO_SECRET"))
            .withEnv("SPRING_PROFILES_ACTIVE", "test")
            .withEnv("SIMULACAO_RESULTADO", resultado)
            .withEnv("SIMULACAO_RESULTADOPAGAR", "ACEITO")
            .waitingFor(Wait.forLogMessage(".*Started PagamentoExternoApplication.*\\n", 1)
                .withStartupTimeout(Duration.ofMinutes(3)));
        externo.start();
        return externo;
    }

    private static Criacao criar(GenericContainer<?> externo, UUID chave) {
        return servico(externo).criar("cartao", new BigDecimal("100.00"), chave);
    }

    private static Criacao.Criada criada(PagamentoExternoService servico) {
        return assertInstanceOf(Criacao.Criada.class, servico.criar("cartao", new BigDecimal("100.00"), UUID.randomUUID()));
    }

    private static PagamentoExternoService servico(GenericContainer<?> externo) {
        return new PagamentoExternoService(urlBase(externo),
            CredenciaisDev.de("PAGAMENTO_EXTERNO_ID"), CredenciaisDev.de("PAGAMENTO_EXTERNO_SECRET"));
    }

    private static String urlBase(GenericContainer<?> externo) {
        return "http://" + externo.getHost() + ":" + externo.getMappedPort(PORTA);
    }

    private static int transacoesComChave(UUID chave) {
        try (Connection conexao = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             PreparedStatement consulta = conexao.prepareStatement("select count(*) from pagamentos where chave_idempotencia = ?")) {
            consulta.setObject(1, chave);
            try (ResultSet resultado = consulta.executeQuery()) {
                resultado.next();
                return resultado.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

}
