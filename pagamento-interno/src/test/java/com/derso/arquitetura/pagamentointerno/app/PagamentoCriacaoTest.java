package com.derso.arquitetura.pagamentointerno.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import com.derso.arquitetura.webbase.teste.CredenciaisDev;
import com.derso.arquitetura.webbase.teste.PostgresTestcontainersConfig;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService;
import com.derso.arquitetura.pagamentointerno.PagamentoRepository;
import com.derso.arquitetura.pagamentointerno.dto.CriarPagamentoRequest;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Cancelamento;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Consulta;
import com.derso.arquitetura.pagamentointerno.PagamentoExternoService.Criacao;
import com.derso.arquitetura.pagamentointerno.dto.PagamentoDTO;
import com.derso.arquitetura.pagamentointerno.entity.StatusPagamento;
import com.derso.arquitetura.pagamentointerno.sessaocompra.SessaoCompraClient;
import com.derso.arquitetura.sagas.Messaging;
import com.derso.arquitetura.sagas.RabbitMQTestcontainersConfig;

import tools.jackson.databind.json.JsonMapper;

// Fronteira HTTP com pagamento-externo mockada — contrato real em PagamentoExternoServiceIntegrationTest.
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({ "web", "test" })
@Import({ PostgresTestcontainersConfig.class, RabbitMQTestcontainersConfig.class })
class PagamentoCriacaoTest {

    // defaults de application.yaml (internal-backend.clients)
    private static final String CLIENT_ID = CredenciaisDev.de("SESSAO_COMPRA_ID");
    private static final String CLIENT_SECRET = CredenciaisDev.de("SESSAO_COMPRA_SECRET");

    private final JsonMapper objectMapper = new JsonMapper();
    private final List<UUID> sessoesUsadas = new ArrayList<>();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PagamentoRepository repositorio;

    @MockitoBean
    private PagamentoExternoService externo;

    // mesmos mocks de PagamentoWebhookTest: definição igual = contexto em cache compartilhado
    @MockitoBean
    private SessaoCompraClient sessaoCompra;

    @MockitoBean
    private Messaging sagas;

    @AfterEach
    void apagaPagamentosCriados() {
        sessoesUsadas.forEach(id -> jdbc.update("delete from pagamentos where id_sessao_compra = ?", id));
    }

    @Test
    void sucessoGravaLinhaAguardandoEDevolveIdInternoEUrl() throws Exception {
        UUID idSessao = novaSessao();
        CriarPagamentoRequest pedido = novoPedido();
        Criacao.Criada resposta = respostaDoGateway();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(resposta);

        PagamentoDTO dto = criar(idSessao, pedido)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.idExterno").doesNotExist())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals(dto.id(), linha.get("id"));
        assertEquals("AGUARDANDO_PAGAMENTO", linha.get("status"));
        assertEquals(resposta.idTransacao(), linha.get("id_externo"));
        assertEquals(resposta.urlPagamento(), linha.get("url_pagamento"));
        assertEquals(resposta.urlPagamento(), dto.urlPagamento());
        assertEquals(StatusPagamento.AGUARDANDO_PAGAMENTO, dto.status());
        assertEquals(resposta.vencimento(), dto.vencimento());
        assertEquals(resposta.vencimento(), ((Timestamp) linha.get("vencimento")).toLocalDateTime().toInstant(ZoneOffset.UTC));
        assertEquals(pedido.idReservaHotel(), linha.get("id_reserva_hotel"));
        assertEquals(pedido.idReservaVooIda(), linha.get("id_reserva_voo_ida"));
        assertEquals(pedido.idReservaVooVolta(), linha.get("id_reserva_voo_volta"));
        assertNotEquals(resposta.idTransacao(), dto.id());
    }

    @Test
    void transacaoExpiradaNoGatewayAbreTentativaNovaNaMesmaChamada() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada nova = respostaDoGateway();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Expirada())
            .thenReturn(nova);

        PagamentoDTO dto = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        List<UUID> chaves = chavesEnviadas(2);
        assertNotEquals(chaves.get(0), chaves.get(1));
        assertEquals(nova.urlPagamento(), dto.urlPagamento());
        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals("AGUARDANDO_PAGAMENTO", linha.get("status"));
        assertEquals(nova.idTransacao(), linha.get("id_externo"));
    }

    // Chave trocada nesta chamada não tem como já ter vencido lá: imprevisto, falha alto sem nova tentativa
    @Test
    void segundaExpiradaNaMesmaChamadaFalhaAltoELiberaAJanela() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Expirada())
            .thenReturn(new Criacao.Expirada())
            .thenReturn(respostaDoGateway());

        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());

        verify(externo, times(2)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals("CRIANDO", linha.get("status"));
        assertNull(linha.get("tentativa_em"));

        criar(idSessao, novoPedido()).andExpect(status().isOk());
    }

    @Test
    void expiradaDepoisDeRenovarFalhaAlto() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada antiga = respostaDoGateway(Duration.ofMinutes(1));
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(antiga)
            .thenReturn(new Criacao.Expirada());
        when(externo.cancelar(antiga.idTransacao())).thenReturn(new Cancelamento.Encerrada());
        criar(idSessao, novoPedido()).andExpect(status().isOk());

        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());

        verify(externo, times(2)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
    }

    // Reversão da SAGA: sessão volta pro pedido e o avanço seguinte abre tentativa nova no gateway
    @Test
    void depoisDoEstornoAvancarDeNovoAbreTentativaNova() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada estornada = respostaDoGateway();
        Criacao.Criada nova = respostaDoGateway();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(estornada, nova);
        criar(idSessao, novoPedido()).andExpect(status().isOk());
        UUID id = (UUID) linhaDaSessao(idSessao).get("id");
        jdbc.update("update pagamentos set status = 'PAGO' where id = ?", id);

        assertEquals(1, repositorio.reabrirAposEstorno(id, estornada.idTransacao(), UUID.randomUUID()));

        criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("AGUARDANDO_PAGAMENTO"))
            .andExpect(jsonPath("$.urlPagamento").value(nova.urlPagamento()));
        List<UUID> chaves = chavesEnviadas(2);
        assertNotEquals(chaves.get(0), chaves.get(1));
        assertEquals(nova.idTransacao(), linhaDaSessao(idSessao).get("id_externo"));
    }

    @Test
    void comUrlJaObtidaDevolveAMesmaSemChamarOGateway() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(respostaDoGateway());

        String primeira = criar(idSessao, novoPedido()).andReturn().getResponse().getContentAsString();
        String segunda = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        assertEquals(lerDTO(primeira), lerDTO(segunda));
        verify(externo, times(1)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
    }

    @Test
    void linkPertoDeVencerCancelaNoGatewayEEntregaOutro() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada antiga = respostaDoGateway(Duration.ofMinutes(1));
        Criacao.Criada nova = respostaDoGateway();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(antiga).thenReturn(nova);
        when(externo.cancelar(antiga.idTransacao())).thenReturn(new Cancelamento.Encerrada());

        PagamentoDTO primeira = criar(idSessao, novoPedido()).andReturn().getResponse().getContentAsString().transform(this::lerDTO);
        PagamentoDTO renovada = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        verify(externo).cancelar(antiga.idTransacao());
        List<UUID> chaves = chavesEnviadas(2);
        assertNotEquals(chaves.get(0), chaves.get(1));
        assertEquals(primeira.id(), renovada.id());
        assertEquals(nova.urlPagamento(), renovada.urlPagamento());
        assertEquals(nova.vencimento(), renovada.vencimento());
        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals("AGUARDANDO_PAGAMENTO", linha.get("status"));
        assertEquals(nova.idTransacao(), linha.get("id_externo"));
    }

    @Test
    void renovacaoQueAchaPagoRespondePagoSemTrocarATentativa() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada antiga = respostaDoGateway(Duration.ofMinutes(1));
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(antiga);
        when(externo.cancelar(antiga.idTransacao())).thenReturn(new Cancelamento.NaoCancelavel());
        when(externo.consultar(antiga.idTransacao())).thenReturn(new Consulta.Paga());

        criar(idSessao, novoPedido()).andExpect(status().isOk());
        PagamentoDTO dto = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        assertEquals(StatusPagamento.PAGO, dto.status());
        assertNull(dto.urlPagamento());
        verify(externo, times(1)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals("AGUARDANDO_PAGAMENTO", linha.get("status"));
        assertEquals(antiga.idTransacao(), linha.get("id_externo"));
    }

    // Webhook já gravou o pago, a sessão ainda não sabe (intenção pendente) e o front avança de novo
    @Test
    void linhaJaPagaRespondePagoSemChamarOGateway() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(respostaDoGateway());
        criar(idSessao, novoPedido()).andExpect(status().isOk());
        jdbc.update("update pagamentos set status = 'PAGO' where id_sessao_compra = ?", idSessao);

        PagamentoDTO dto = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        assertEquals(StatusPagamento.PAGO, dto.status());
        verify(externo, times(1)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
        verify(externo, never()).cancelar(any());
    }

    @Test
    void falhaAmbiguaNoCancelamentoMantemOLinkEARetentativaCancelaDeNovo() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada antiga = respostaDoGateway(Duration.ofMinutes(1));
        Criacao.Criada nova = respostaDoGateway();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenReturn(antiga).thenReturn(nova);
        when(externo.cancelar(antiga.idTransacao()))
            .thenReturn(new Cancelamento.Ambigua(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY, new byte[0], null)))
            .thenReturn(new Cancelamento.Encerrada());

        criar(idSessao, novoPedido()).andExpect(status().isOk());
        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());
        Map<String, Object> depoisDaFalha = linhaDaSessao(idSessao);
        assertEquals("AGUARDANDO_PAGAMENTO", depoisDaFalha.get("status"));
        assertEquals(antiga.idTransacao(), depoisDaFalha.get("id_externo"));

        PagamentoDTO renovada = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        verify(externo, times(2)).cancelar(antiga.idTransacao());
        assertEquals(nova.urlPagamento(), renovada.urlPagamento());
    }

    @Test
    void falhaAmbiguaMantemCriandoEARetentativaRepeteAMesmaChave() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Ambigua(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY, new byte[0], null)))
            .thenReturn(respostaDoGateway());

        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());
        Map<String, Object> depoisDaFalha = linhaDaSessao(idSessao);
        assertEquals("CRIANDO", depoisDaFalha.get("status"));
        assertNull(depoisDaFalha.get("url_pagamento"));

        criar(idSessao, novoPedido()).andExpect(status().isOk());

        List<UUID> chaves = chavesEnviadas(2);
        assertEquals(chaves.get(0), chaves.get(1));
        assertEquals(depoisDaFalha.get("chave_idempotencia"), chaves.get(0));
    }

    @Test
    void falhaCertaDevolve409MantemCriandoEARetentativaUsaChaveNova() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Recusada())
            .thenReturn(respostaDoGateway());

        criar(idSessao, novoPedido()).andExpect(status().isConflict());
        assertEquals("CRIANDO", linhaDaSessao(idSessao).get("status"));

        criar(idSessao, novoPedido()).andExpect(status().isOk());

        List<UUID> chaves = chavesEnviadas(2);
        assertNotEquals(chaves.get(0), chaves.get(1));
    }

    @Test
    void corpoComCampoNuloRetorna400SemChamarExterno() throws Exception {
        String semReservaHotel = "{\"idReservaVooIda\":\"" + UUID.randomUUID()
            + "\",\"idReservaVooVolta\":\"" + UUID.randomUUID() + "\"}";

        mockMvc.perform(comCredencial(put("/pagamentos/{id}", novaSessao()), CLIENT_SECRET).content(semReservaHotel))
            .andExpect(status().isBadRequest());

        verify(externo, never()).criar(anyString(), any(BigDecimal.class), any(UUID.class));
    }

    @Test
    void secretErradoRetorna401SemChamarExterno() throws Exception {
        mockMvc.perform(comCredencial(put("/pagamentos/{id}", novaSessao()), "secret-errado").content(json(novoPedido())))
            .andExpect(status().isUnauthorized());

        verify(externo, never()).criar(anyString(), any(BigDecimal.class), any(UUID.class));
    }

    @Test
    void semCredencialRetorna401() throws Exception {
        mockMvc.perform(put("/pagamentos/{id}", novaSessao()).contentType(MediaType.APPLICATION_JSON).content(json(novoPedido())))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void timeoutMantemCriandoEARetentativaRepeteAMesmaChave() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Ambigua(new ResourceAccessException("Read timed out")))
            .thenReturn(respostaDoGateway());

        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());
        assertEquals("CRIANDO", linhaDaSessao(idSessao).get("status"));

        criar(idSessao, novoPedido()).andExpect(status().isOk());

        List<UUID> chaves = chavesEnviadas(2);
        assertEquals(chaves.get(0), chaves.get(1));
    }

    // Ex.: status que a tradução não conhece — falha alto, mas libera a janela pra retentativa não esperar
    @Test
    void imprevistoNoGatewayLiberaAJanelaEARetentativaRepeteAMesmaChave() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenThrow(new IllegalStateException("Status não tratado na criação da transação"))
            .thenReturn(respostaDoGateway());

        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());
        assertNull(linhaDaSessao(idSessao).get("tentativa_em"));

        PagamentoDTO dto = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        assertEquals(StatusPagamento.AGUARDANDO_PAGAMENTO, dto.status());
        List<UUID> chaves = chavesEnviadas(2);
        assertEquals(chaves.get(0), chaves.get(1));
    }

    @Test
    void chamadaDentroDaJanelaDeOutraEmVooRespondeCriandoSemChamarOGateway() throws Exception {
        UUID idSessao = novaSessao();
        Criacao.Criada resposta = respostaDoGateway();
        CountDownLatch primeiraNoGateway = new CountDownLatch(1);
        CountDownLatch liberaPrimeira = new CountDownLatch(1);
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenAnswer(invocacao -> {
            primeiraNoGateway.countDown();
            liberaPrimeira.await(10, TimeUnit.SECONDS);
            return resposta;
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> primeira = pool.submit(() -> criar(idSessao, novoPedido()).andReturn());
            primeiraNoGateway.await(10, TimeUnit.SECONDS);

            PagamentoDTO aguarde = criar(idSessao, novoPedido())
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().transform(this::lerDTO);
            assertEquals(StatusPagamento.CRIANDO, aguarde.status());
            assertNull(aguarde.urlPagamento());
            liberaPrimeira.countDown();

            assertEquals(200, primeira.get(20, TimeUnit.SECONDS).getResponse().getStatus());
        } finally {
            pool.shutdownNow();
        }

        verify(externo, times(1)).criar(anyString(), any(BigDecimal.class), any(UUID.class));
        assertEquals(resposta.urlPagamento(), criar(idSessao, novoPedido()).andReturn().getResponse().getContentAsString().transform(this::lerDTO).urlPagamento());
        assertEquals(1, jdbc.queryForObject("select count(*) from pagamentos where id_sessao_compra = ?", Integer.class, idSessao));
    }

    // processo caiu com a chamada em voo: a linha fica ocupada até a janela passar
    @Test
    void janelaOcupadaSemChamadaEmVooSoRepeteAChaveDepoisQueExpira() throws Exception {
        UUID idSessao = novaSessao();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class)))
            .thenReturn(new Criacao.Ambigua(new ResourceAccessException("Read timed out")))
            .thenReturn(respostaDoGateway());
        criar(idSessao, novoPedido()).andExpect(status().is5xxServerError());
        ocuparJanela(idSessao, Instant.now());

        PagamentoDTO aguarde = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);
        assertEquals(StatusPagamento.CRIANDO, aguarde.status());
        verify(externo, times(1)).criar(anyString(), any(BigDecimal.class), any(UUID.class));

        ocuparJanela(idSessao, Instant.now().minus(Duration.ofSeconds(9)));
        PagamentoDTO dto = criar(idSessao, novoPedido())
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString().transform(this::lerDTO);

        assertEquals(StatusPagamento.AGUARDANDO_PAGAMENTO, dto.status());
        List<UUID> chaves = chavesEnviadas(2);
        assertEquals(chaves.get(0), chaves.get(1));
    }

    @Test
    void tentativaTrocadaDuranteACriacaoFalhaSemRegistrarAUrlDaAntiga() throws Exception {
        UUID idSessao = novaSessao();
        CountDownLatch primeiraNoGateway = new CountDownLatch(1);
        CountDownLatch liberaPrimeira = new CountDownLatch(1);
        AtomicInteger chamadas = new AtomicInteger();
        when(externo.criar(anyString(), any(BigDecimal.class), any(UUID.class))).thenAnswer(invocacao -> {
            if (chamadas.incrementAndGet() == 1) {
                primeiraNoGateway.countDown();
                liberaPrimeira.await(10, TimeUnit.SECONDS);
                return respostaDoGateway();
            }
            return new Criacao.Recusada();
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> primeira = pool.submit(() -> criar(idSessao, novoPedido()).andReturn());
            primeiraNoGateway.await(10, TimeUnit.SECONDS);
            ocuparJanela(idSessao, Instant.now().minus(Duration.ofSeconds(9)));

            // janela vencida com a primeira ainda pendurada: segunda chamada leva falha certa e troca a chave enquanto a primeira ainda espera o gateway
            criar(idSessao, novoPedido()).andExpect(status().isConflict());
            liberaPrimeira.countDown();

            assertEquals(500, primeira.get(20, TimeUnit.SECONDS).getResponse().getStatus());
        } finally {
            pool.shutdownNow();
        }

        List<UUID> chaves = chavesEnviadas(2);
        Map<String, Object> linha = linhaDaSessao(idSessao);
        assertEquals("CRIANDO", linha.get("status"));
        assertNull(linha.get("url_pagamento"));
        assertNotEquals(chaves.get(0), linha.get("chave_idempotencia"));
    }

    private ResultActions criar(UUID idSessao, CriarPagamentoRequest pedido) throws Exception {
        return mockMvc.perform(comCredencial(put("/pagamentos/{id}", idSessao), CLIENT_SECRET).content(json(pedido)));
    }

    private List<UUID> chavesEnviadas(int chamadas) {
        ArgumentCaptor<UUID> chave = ArgumentCaptor.forClass(UUID.class);
        verify(externo, times(chamadas)).criar(anyString(), any(BigDecimal.class), chave.capture());
        return chave.getAllValues();
    }

    private UUID novaSessao() {
        UUID id = UUID.randomUUID();
        sessoesUsadas.add(id);
        return id;
    }

    private static CriarPagamentoRequest novoPedido() {
        return new CriarPagamentoRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    private static Criacao.Criada respostaDoGateway() {
        return respostaDoGateway(Duration.ofMinutes(15));
    }

    private static Criacao.Criada respostaDoGateway(Duration prazo) {
        UUID idTransacao = UUID.randomUUID();
        return new Criacao.Criada(idTransacao, "http://gateway/pagar/" + idTransacao, vencimentoNoGateway(prazo));
    }

    private static Instant vencimentoNoGateway() {
        return vencimentoNoGateway(Duration.ofMinutes(15));
    }

    // truncado: o Postgres guarda microssegundos
    private static Instant vencimentoNoGateway(Duration prazo) {
        return Instant.now().plus(prazo).truncatedTo(ChronoUnit.MICROS);
    }

    private void ocuparJanela(UUID idSessao, Instant inicio) {
        // coluna sem fuso, gravada em UTC pelo Hibernate
        jdbc.update("update pagamentos set tentativa_em = ? where id_sessao_compra = ?", LocalDateTime.ofInstant(inicio, ZoneOffset.UTC), idSessao);
    }

    private Map<String, Object> linhaDaSessao(UUID idSessao) {
        return jdbc.queryForMap("select * from pagamentos where id_sessao_compra = ?", idSessao);
    }

    private PagamentoDTO lerDTO(String corpo) {
        try {
            return objectMapper.readValue(corpo, PagamentoDTO.class);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String json(Object objeto) throws Exception {
        return objectMapper.writeValueAsString(objeto);
    }

    private static MockHttpServletRequestBuilder comCredencial(MockHttpServletRequestBuilder req, String secret) {
        return req
            .contentType(MediaType.APPLICATION_JSON)
            .header("X-Client-Id", CLIENT_ID)
            .header("X-Client-Secret", secret);
    }

}
