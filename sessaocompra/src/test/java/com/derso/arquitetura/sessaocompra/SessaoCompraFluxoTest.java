package com.derso.arquitetura.sessaocompra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.webbase.teste.PostgresTestcontainersConfig;
import com.derso.arquitetura.sessaocompra.app.dto.CriacaoSessaoResponse;
import com.derso.arquitetura.sessaocompra.entity.SessaoCompra;
import com.derso.arquitetura.sessaocompra.timeout.TimeoutTask;
import com.derso.arquitetura.sessaocompra.pagamentointerno.PagamentoInternoClient;
import com.derso.arquitetura.sessaocompra.pagamentointerno.PagamentoInternoClient.SituacaoPagamento;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoClient.Cancelamento;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoClient.PreReserva;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoHotelClient;
import com.derso.arquitetura.sessaocompra.reservasinterno.ReservasInternoVooClient;
import com.derso.arquitetura.webbase.jwt.UsuarioAutenticado;
import com.derso.arquitetura.webbase.teste.CredenciaisDev;
import com.fasterxml.jackson.databind.ObjectMapper;

// reservas-interno e pagamento-interno mockados na fronteira HTTP — foco aqui é segurança/persistência
// de sessaocompra. Integração com os serviços reais é teste @Tag("integrado") (docs/testing-strategy.md).
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({ "web", "test" })
@Import({ PostgresTestcontainersConfig.class, ChavesJwtDeTeste.class })
class SessaoCompraFluxoTest {

    private static final String URL_PAGAMENTO = "http://gateway/pagar/123";
    private static final Instant VENCIMENTO = Instant.parse("2030-01-01T12:15:00Z");
    private static final String CLIENT_ID = CredenciaisDev.de("PAGAMENTO_INTERNO_ID");
    private static final String CLIENT_SECRET = CredenciaisDev.de("PAGAMENTO_INTERNO_SECRET");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<UUID> sessoesCriadas = new ArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SessaoCompraRepository repositorio;

    @Autowired
    private SessaoCompraService servico;

    @MockitoBean
    private ReservasInternoHotelClient hotelClient;

    @MockitoBean
    private ReservasInternoVooClient vooClient;

    @MockitoBean
    private PagamentoInternoClient pagamentoInternoClient;

    @BeforeEach
    void mockaReservasInterno() {
        when(hotelClient.criar(any())).thenAnswer(invocation -> new PreReserva.Feita(UUID.randomUUID()));
        when(hotelClient.trocar(any(), any())).thenAnswer(invocation -> new PreReserva.Feita(UUID.randomUUID()));
        when(vooClient.criar(any())).thenAnswer(invocation -> new PreReserva.Feita(UUID.randomUUID()));
        when(vooClient.trocar(any(), any())).thenAnswer(invocation -> new PreReserva.Feita(UUID.randomUUID()));
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenReturn(aguardandoPagamento());
        when(hotelClient.cancelar(any())).thenReturn(new Cancelamento.Cancelada());
        when(vooClient.cancelar(any())).thenReturn(new Cancelamento.Cancelada());
    }

    @AfterEach
    void apagaSessoesCriadas() {
        sessoesCriadas.forEach(id -> jdbc.update("delete from sessao_compra where id = ?", id));
    }

    @Test
    void criarSessaoGravaIniciadaDoClienteComInstanteDeInicio() throws Exception {
        UUID cliente = UUID.randomUUID();

        UUID sessao = criarSessao(cliente);

        Map<String, Object> linha = linha(sessao);
        assertEquals("INICIADA", linha.get("status"));
        assertEquals(cliente, linha.get("id_customer"));
        assertNotNull(linha.get("start_time"));
        assertEquals(instante(linha.get("start_time")).plus(SessaoCompra.PRAZO_INICIADA), instante(linha.get("prazo_iniciada")));
        assertNull(linha.get("id_reserva_hotel"));
        assertNull(linha.get("id_reserva_voo_ida"));
        assertNull(linha.get("id_reserva_voo_volta"));
    }

    @Test
    void cadaItemGravaAReservaDevolvidaNaColunaCerta() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessao(cliente);
        UUID hotel = UUID.randomUUID();
        UUID ida = UUID.randomUUID();
        UUID volta = UUID.randomUUID();

        when(hotelClient.criar(cliente)).thenReturn(new PreReserva.Feita(hotel));
        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isOk());
        assertEquals(hotel, linha(sessao).get("id_reserva_hotel"));
        assertNull(linha(sessao).get("id_reserva_voo_ida"));
        assertNull(linha(sessao).get("id_reserva_voo_volta"));

        when(vooClient.criar(cliente)).thenReturn(new PreReserva.Feita(ida));
        putComoCliente(sessao, "/voo-ida", cliente).andExpect(status().isOk());
        assertEquals(ida, linha(sessao).get("id_reserva_voo_ida"));
        assertNull(linha(sessao).get("id_reserva_voo_volta"));

        when(vooClient.criar(cliente)).thenReturn(new PreReserva.Feita(volta));
        putComoCliente(sessao, "/voo-volta", cliente).andExpect(status().isOk());

        Map<String, Object> linha = linha(sessao);
        assertEquals(hotel, linha.get("id_reserva_hotel"));
        assertEquals(ida, linha.get("id_reserva_voo_ida"));
        assertEquals(volta, linha.get("id_reserva_voo_volta"));
    }

    @Test
    void fluxoFelizAceitaOrdemLivreEDestravaPagamentoSoQuandoCompleto() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessao(cliente);

        // ordem embaralhada de propósito: volta, hotel, ida
        putComoCliente(sessao, "/voo-volta", cliente).andExpect(status().isOk());
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isConflict());

        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isOk());
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isConflict());

        putComoCliente(sessao, "/voo-ida", cliente).andExpect(status().isOk());
        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("PAGAR"))
            .andExpect(jsonPath("$.urlPagamento").value(URL_PAGAMENTO))
            .andExpect(jsonPath("$.vencimento").value(VENCIMENTO.toString()));

        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void iniciarPagamentoMandaOsIdsGravadosProPagamentoInterno() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        Map<String, Object> antes = linha(sessao);

        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());

        verify(pagamentoInternoClient).criar(
            sessao,
            (UUID) antes.get("id_reserva_hotel"),
            (UUID) antes.get("id_reserva_voo_ida"),
            (UUID) antes.get("id_reserva_voo_volta"));
    }

    @Test
    void falhaAoCriarPagamentoMantemCriandoERetentativaRepeteOPut() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenReturn(pagamentoInternoFora())
            .thenReturn(aguardandoPagamento());

        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isConflict());
        assertEquals("CRIANDO_PAGAMENTO", linha(sessao).get("status"));

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.urlPagamento").value(URL_PAGAMENTO));

        verify(pagamentoInternoClient, times(2)).criar(any(), any(), any(), any());
        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void timeoutDesfazAsPreReservasDaSessaoIniciadaExpirada() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        Map<String, Object> antes = linha(sessao);
        expirar(sessao);

        new TimeoutTask(repositorio, servico).processaTimeouts();

        verify(hotelClient).cancelar((UUID) antes.get("id_reserva_hotel"));
        verify(vooClient).cancelar((UUID) antes.get("id_reserva_voo_ida"));
        verify(vooClient).cancelar((UUID) antes.get("id_reserva_voo_volta"));
        assertEquals("CANCELADA", linha(sessao).get("status"));
    }

    @Test
    void timeoutLimpaSessaoLargadaComPagamentoSoDepoisDaTolerancia() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        TimeoutTask timeout = new TimeoutTask(repositorio, servico);

        expirar(sessao);
        timeout.processaTimeouts();
        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));

        iniciadaHa(sessao, SessaoCompra.TOLERANCIA_LIMPEZA.plus(Duration.ofMinutes(1)));
        timeout.processaTimeouts();
        assertEquals("CANCELADA", linha(sessao).get("status"));
    }

    @Test
    void pagamentoEfetuadoTiraDeEfetuandoPagamento() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());

        putComoServico(sessao, "/pagamento-efetuado")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.desfecho").value("EFETUADO"));

        assertEquals("PAGAMENTO_EFETUADO", linha(sessao).get("status"));
    }

    @Test
    void pagamentoEfetuadoRepetidoRespondeJaEfetuado() throws Exception {
        UUID sessao = sessaoPaga(UUID.randomUUID());

        putComoServico(sessao, "/pagamento-efetuado")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.desfecho").value("JA_EFETUADO"))
            .andExpect(jsonPath("$.status").value("PAGAMENTO_EFETUADO"));
    }

    @Test
    void pagamentoEfetuadoComSessaoCanceladaRespondeEncerradaSemMexer() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        jdbc.update("update sessao_compra set status = 'CANCELADA' where id = ?", sessao);

        putComoServico(sessao, "/pagamento-efetuado")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.desfecho").value("SESSAO_ENCERRADA"))
            .andExpect(jsonPath("$.status").value("CANCELADA"));

        assertEquals("CANCELADA", linha(sessao).get("status"));
    }

    @Test
    void pagamentoEfetuadoEmEstadoNaoTratadoFalhaAlto() throws Exception {
        UUID sessao = criarSessaoCompleta(UUID.randomUUID());

        putComoServico(sessao, "/pagamento-efetuado").andExpect(status().is5xxServerError());

        assertEquals("INICIADA", linha(sessao).get("status"));
    }

    @Test
    void recusaDepoisDoPagoRespondeJaEfetuadoSemMexer() throws Exception {
        UUID sessao = sessaoPaga(UUID.randomUUID());

        putComoServico(sessao, "/pagamento-recusado")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.desfecho").value("JA_EFETUADO"));

        assertEquals("PAGAMENTO_EFETUADO", linha(sessao).get("status"));
    }

    @Test
    void recusaMarcaRecusadoEAvancarDeNovoVoltaPraEfetuandoPagamento() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());

        putComoServico(sessao, "/pagamento-recusado").andExpect(status().isOk());
        assertEquals("PAGAMENTO_RECUSADO", linha(sessao).get("status"));

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("PAGAR"))
            .andExpect(jsonPath("$.urlPagamento").value(URL_PAGAMENTO));

        verify(pagamentoInternoClient, times(2)).criar(any(), any(), any(), any());
        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    // usuário pagou direto no gateway, pela mesma URL, depois da recusa
    @Test
    void pagamentoEfetuadoAceitaVindoDeRecusado() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        putComoServico(sessao, "/pagamento-recusado").andExpect(status().isOk());

        putComoServico(sessao, "/pagamento-efetuado").andExpect(status().isOk());

        assertEquals("PAGAMENTO_EFETUADO", linha(sessao).get("status"));
    }

    @Test
    void timeoutLimpaSessaoRecusadaSoDepoisDaTolerancia() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        putComoServico(sessao, "/pagamento-recusado").andExpect(status().isOk());
        TimeoutTask timeout = new TimeoutTask(repositorio, servico);

        expirar(sessao);
        timeout.processaTimeouts();
        assertEquals("PAGAMENTO_RECUSADO", linha(sessao).get("status"));

        iniciadaHa(sessao, SessaoCompra.TOLERANCIA_LIMPEZA.plus(Duration.ofMinutes(1)));
        timeout.processaTimeouts();
        assertEquals("CANCELADA", linha(sessao).get("status"));
    }

    // F5 depois do webhook: já está lá, responde a etapa sem pedir pagamento de novo
    @Test
    void avancarComSessaoPagaRespondeJaPago() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = sessaoPaga(cliente);

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("JA_PAGO"));

        verify(pagamentoInternoClient, times(1)).criar(any(), any(), any(), any());
        assertEquals("PAGAMENTO_EFETUADO", linha(sessao).get("status"));
    }

    @Test
    void avancarComViagemReservadaRespondeAEtapa() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = sessaoPaga(cliente);
        assertTrue(servico.viagemReservada(sessao));

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("VIAGEM_RESERVADA"));

        verify(pagamentoInternoClient, times(1)).criar(any(), any(), any(), any());
    }

    @Test
    void fimDaSagaComSucessoFechaAViagem() throws Exception {
        UUID sessao = sessaoPaga(UUID.randomUUID());

        assertTrue(servico.viagemReservada(sessao));

        assertEquals("VIAGEM_RESERVADA", linha(sessao).get("status"));
    }

    // ex.: PUT da sessão ainda com o job de pendências quando a SAGA chega ao fim
    @Test
    void fimDaSagaComSessaoForaDePagamentoEfetuadoNaoMexe() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());

        assertFalse(servico.viagemReservada(sessao));
        assertFalse(servico.voltarAoPedido(sessao));

        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void fimDaCompensacaoVoltaAoPedidoComPrazoReiniciadoEOTimeoutNaoRecolhe() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = sessaoPaga(cliente);
        iniciadaHa(sessao, Duration.ofMinutes(20));
        Instant antes = Instant.now();

        assertTrue(servico.voltarAoPedido(sessao));

        Map<String, Object> linha = linha(sessao);
        assertEquals("INICIADA", linha.get("status"));
        Instant prazo = instante(linha.get("prazo_iniciada"));
        assertFalse(prazo.isBefore(antes.plus(SessaoCompra.PRAZO_INICIADA).truncatedTo(ChronoUnit.MILLIS)));
        assertFalse(prazo.isAfter(Instant.now().plus(SessaoCompra.PRAZO_INICIADA)));

        new TimeoutTask(repositorio, servico).processaTimeouts();
        assertEquals("INICIADA", linha(sessao).get("status"));

        // de volta ao pedido, aceita alteração de novo
        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isOk());
    }

    @Test
    void prazoReiniciadoAoVoltarAoPedidoNaoPassaDoTeto() throws Exception {
        UUID sessao = sessaoPaga(UUID.randomUUID());
        iniciadaHa(sessao, SessaoCompra.TETO.minus(Duration.ofMinutes(5)));

        assertTrue(servico.voltarAoPedido(sessao));

        Map<String, Object> linha = linha(sessao);
        assertEquals(instante(linha.get("start_time")).plus(SessaoCompra.TETO), instante(linha.get("prazo_iniciada")));
    }

    @Test
    void falhaAoDesfazerPreReservasNoTimeoutRegistraFalhaCancelamento() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        when(hotelClient.cancelar(any())).thenReturn(new Cancelamento.Ambigua(new ResourceAccessException("reservas-interno fora")));
        expirar(sessao);

        new TimeoutTask(repositorio, servico).processaTimeouts();

        assertEquals("FALHA_CANCELAMENTO", linha(sessao).get("status"));
    }

    @Test
    void alteracaoComCriacaoDoPagamentoPendenteRecusaSemTocarReservas() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenReturn(pagamentoInternoFora());
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isConflict());
        Object hotelAntes = linha(sessao).get("id_reserva_hotel");

        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isConflict());

        verify(hotelClient, never()).trocar(any(), any());
        assertEquals(hotelAntes, linha(sessao).get("id_reserva_hotel"));
    }

    @Test
    void iniciarPagamentoDeNovoRepeteOPutEDevolveAMesmaUrl() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);

        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.urlPagamento").value(URL_PAGAMENTO));

        verify(pagamentoInternoClient, times(2)).criar(any(), any(), any(), any());
        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void jaPagoRespondeAEtapaSemMexerNaSessao() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenReturn(new SituacaoPagamento.Pago());

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("JA_PAGO"))
            .andExpect(jsonPath("$.urlPagamento").doesNotExist());

        assertEquals("EFETUANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void criacaoEmAndamentoRespondeAguardarEMantemCriando() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenReturn(new SituacaoPagamento.EmCriacao());

        putComoCliente(sessao, "/iniciando-pagamento", cliente)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.etapa").value("AGUARDAR"))
            .andExpect(jsonPath("$.urlPagamento").doesNotExist());

        assertEquals("CRIANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void estadoDePagamentoNaoTratadoFalhaAltoEMantemCriando() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        // A tradução do status desconhecido está em PagamentoInternoClientTraducaoTest
        when(pagamentoInternoClient.criar(any(), any(), any(), any()))
            .thenThrow(new IllegalStateException("Status de pagamento não tratado: INESPERADO"));

        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().is5xxServerError());

        assertEquals("CRIANDO_PAGAMENTO", linha(sessao).get("status"));
    }

    @Test
    void iniciarPagamentoEmSessaoFinalizadaRecusaSemChamarPagamentoInterno() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        jdbc.update("update sessao_compra set status = 'CANCELADA' where id = ?", sessao);

        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isConflict());

        verify(pagamentoInternoClient, never()).criar(any(), any(), any(), any());
    }

    @Test
    void alteracaoDepoisDoPagamentoIniciadoRecusaSemTocarReservas() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        Object hotelAntes = linha(sessao).get("id_reserva_hotel");

        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isConflict());

        verify(hotelClient, never()).trocar(any(), any());
        assertEquals(hotelAntes, linha(sessao).get("id_reserva_hotel"));
    }

    @Test
    void reSelecaoTrocaAPreReservaAntigaEmVezDeCriarDeNovo() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessao(cliente);
        UUID primeira = UUID.randomUUID();
        UUID segunda = UUID.randomUUID();
        when(hotelClient.criar(cliente)).thenReturn(new PreReserva.Feita(primeira));
        when(hotelClient.trocar(primeira, cliente)).thenReturn(new PreReserva.Feita(segunda));

        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isOk());
        putComoCliente(sessao, "/hotel", cliente).andExpect(status().isOk());

        verify(hotelClient, times(1)).criar(any());
        verify(hotelClient, times(1)).trocar(eq(primeira), eq(cliente));
        assertEquals(segunda, linha(sessao).get("id_reserva_hotel"));
    }

    @Test
    void falhaNaReservaNaoGravaNadaNaSessao() throws Exception {
        UUID cliente = UUID.randomUUID();
        UUID sessao = criarSessao(cliente);
        when(hotelClient.criar(any())).thenReturn(new PreReserva.Ambigua(new ResourceAccessException("reservas-interno fora")));

        putComoCliente(sessao, "/hotel", cliente).andExpect(status().is5xxServerError());

        assertNull(linha(sessao).get("id_reserva_hotel"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "/hotel", "/voo-ida", "/voo-volta", "/iniciando-pagamento" })
    void endpointsPorItemRejeitamClienteQueNaoEDonoDaSessao(String sufixo) throws Exception {
        UUID dono = UUID.randomUUID();
        UUID outroCliente = UUID.randomUUID();
        UUID sessao = criarSessao(dono);

        putComoCliente(sessao, sufixo, outroCliente).andExpect(status().isForbidden());
    }

    @Test
    void sessaoInexistenteRetorna403SemRevelarQueNaoExiste() throws Exception {
        putComoCliente(UUID.randomUUID(), "/hotel", UUID.randomUUID()).andExpect(status().isForbidden());

        verify(hotelClient, never()).criar(any());
    }

    @Test
    void semAutenticacaoRetorna401() throws Exception {
        mockMvc.perform(post("/sessoes")).andExpect(status().isUnauthorized());
    }

    private UUID criarSessao(UUID idCliente) throws Exception {
        String corpo = mockMvc.perform(post("/sessoes").with(comoCliente(idCliente)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();

        UUID id = objectMapper.readValue(corpo, CriacaoSessaoResponse.class).idSessao();
        sessoesCriadas.add(id);
        return id;
    }

    private UUID criarSessaoCompleta(UUID idCliente) throws Exception {
        UUID sessao = criarSessao(idCliente);
        putComoCliente(sessao, "/hotel", idCliente).andExpect(status().isOk());
        putComoCliente(sessao, "/voo-ida", idCliente).andExpect(status().isOk());
        putComoCliente(sessao, "/voo-volta", idCliente).andExpect(status().isOk());
        return sessao;
    }

    private UUID sessaoPaga(UUID cliente) throws Exception {
        UUID sessao = criarSessaoCompleta(cliente);
        putComoCliente(sessao, "/iniciando-pagamento", cliente).andExpect(status().isOk());
        putComoServico(sessao, "/pagamento-efetuado").andExpect(status().isOk());
        return sessao;
    }

    // INICIADA vence pelo prazo próprio; os outros estados, pela tolerância contada do início
    private void expirar(UUID sessao) {
        iniciadaHa(sessao, SessaoCompra.PRAZO_INICIADA.plus(Duration.ofMinutes(1)));
        jdbc.update("update sessao_compra set prazo_iniciada = ? where id = ?",
            LocalDateTime.ofInstant(Instant.now().minus(Duration.ofMinutes(1)), ZoneOffset.UTC), sessao);
    }

    private static Instant instante(Object timestamp) {
        return ((Timestamp) timestamp).toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private void iniciadaHa(UUID sessao, Duration tempo) {
        Instant inicio = Instant.now().minus(tempo);
        // coluna sem fuso, gravada em UTC pelo Hibernate
        jdbc.update("update sessao_compra set start_time = ? where id = ?", LocalDateTime.ofInstant(inicio, ZoneOffset.UTC), sessao);
    }

    private Map<String, Object> linha(UUID sessao) {
        return jdbc.queryForMap("select * from sessao_compra where id = ?", sessao);
    }

    private ResultActions putComoCliente(UUID sessao, String sufixo, UUID idCliente) throws Exception {
        return mockMvc.perform(put("/sessoes/" + sessao + sufixo).with(comoCliente(idCliente)));
    }

    private ResultActions putComoServico(UUID sessao, String sufixo) throws Exception {
        return mockMvc.perform(put("/servico/sessoes/" + sessao + sufixo)
            .header("X-Client-Id", CLIENT_ID)
            .header("X-Client-Secret", CLIENT_SECRET));
    }

    private RequestPostProcessor comoCliente(UUID idCliente) {
        UsuarioAutenticado usuario = new UsuarioAutenticado(idCliente.toString(), idCliente + "@teste.com");
        Authentication autenticacao = new UsernamePasswordAuthenticationToken(usuario, null, List.of());
        return authentication(autenticacao);
    }

    private static SituacaoPagamento aguardandoPagamento() {
        return new SituacaoPagamento.AguardandoPagamento(URL_PAGAMENTO, VENCIMENTO);
    }

    private static SituacaoPagamento pagamentoInternoFora() {
        return new SituacaoPagamento.Ambiguo(new ResourceAccessException("pagamento-interno fora"));
    }

}
