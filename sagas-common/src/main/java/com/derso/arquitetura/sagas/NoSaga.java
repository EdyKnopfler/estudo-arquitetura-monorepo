package com.derso.arquitetura.sagas;

// Um nó da cadeia: o módulo carrega a entidade e aplica a regra; fila, ciclo de vida e despacho ficam
// no RegistradorSagas. A mensagem diz de que fila veio (um processo pode ser vários nós, ex.: voo-ida e voo-volta).
public interface NoSaga {

    ResultadoHandler executar(MensagemSaga mensagem);

    ResultadoHandler desfazer(MensagemSaga mensagem);

}
