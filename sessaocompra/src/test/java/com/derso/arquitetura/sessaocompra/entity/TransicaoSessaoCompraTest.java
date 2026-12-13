package com.derso.arquitetura.sessaocompra.entity;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class TransicaoSessaoCompraTest {

    @Test
    void nenhumaTransicaoSaiDeSessaoFinalizada() {
        for (TransicaoSessaoCompra transicao : TransicaoSessaoCompra.values()) {
            for (SessaoCompraStatus origem : transicao.origens()) {
                assertFalse(origem.finalizada(), transicao + " sai de " + origem + ", que é finalizada");
            }
        }
    }

}
