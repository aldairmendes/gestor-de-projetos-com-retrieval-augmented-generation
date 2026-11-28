package com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.controller;

import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.BaseIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RecomendacaoAoSalvarTarefaTest extends BaseIntegrationTest {
    @Test
    void criacaoRetornaRankingPersistidoEPermiteAceitarPeloFluxoExistente() throws Exception {
        cadastrarCompetencia(membro.getId(), "Java");

        var resposta = mvc.perform(post("/api/tarefas").param("gerarRecomendacao", "true")
                        .with(as(gerente)).contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Java")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.responsavelId").doesNotExist())
                .andExpect(jsonPath("$.recomendacao.ranking.length()").value(2))
                .andExpect(jsonPath("$.recomendacao.ranking[0].usuarioId").value(membro.getId()))
                .andExpect(jsonPath("$.recomendacao.ranking[0].justificativa").isNotEmpty())
                .andExpect(jsonPath("$.recomendacao.contexto.alternativa").value(true))
                .andReturn().getResponse();
        var dados = objectMapper.readTree(resposta.getContentAsByteArray());
        long tarefaId = dados.path("id").asLong();
        long recomendacaoId = dados.path("recomendacao").path("id").asLong();
        assertEquals(tarefaId, dados.path("recomendacao").path("tarefaId").asLong());
        reload();

        mvc.perform(get("/api/ia/tarefas/{id}/recomendacoes", tarefaId).with(as(gerente)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(recomendacaoId));
        mvc.perform(post("/api/ia/tarefas/{id}/recomendacoes/{recomendacao}/feedback", tarefaId, recomendacaoId)
                        .with(as(gerente)).contentType(APPLICATION_JSON).content("{\"decisao\":\"ACEITA\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.escolhidoId").value(membro.getId()));
    }

    @Test
    void edicaoUsaTecnologiasAtualizadasESalvaRecomendacaoSemTrocarResponsavel() throws Exception {
        cadastrarCompetencia(membro.getId(), "Java");
        tarefa.getTecnologias().add("Python");
        tarefa.setResponsavel(gerente);
        tarefas.saveAndFlush(tarefa);

        mvc.perform(put("/api/tarefas/{id}", tarefa.getId()).param("gerarRecomendacao", "true")
                        .with(as(gerente)).contentType(APPLICATION_JSON)
                        .content(tarefa(projeto.getId(), "Java").replace("\"titulo\"", "\"responsavelId\":"
                                + gerente.getId() + ",\"titulo\"")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responsavelId").value(gerente.getId()))
                .andExpect(jsonPath("$.recomendacao.ranking[0].usuarioId").value(membro.getId()))
                .andExpect(jsonPath("$.recomendacao.ranking[0].pontuacao").value(70.0));
        reload();
        mvc.perform(get("/api/ia/tarefas/{id}/recomendacoes", tarefa.getId()).with(as(gerente)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void transferenciaUsaAEquipeDoDestino() throws Exception {
        var destino = project("Destino", gerente, externo);
        cadastrarCompetencia(externo.getId(), "Java");

        mvc.perform(put("/api/tarefas/{id}", tarefa.getId()).param("gerarRecomendacao", "true")
                        .with(as(gerente)).contentType(APPLICATION_JSON).content(tarefa(destino.getId(), "Java")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projetoId").value(destino.getId()))
                .andExpect(jsonPath("$.recomendacao.ranking.length()").value(2))
                .andExpect(jsonPath("$.recomendacao.ranking[0].usuarioId").value(externo.getId()));
    }

    @Test
    void gravacaoSemSolicitacaoMantemContratoEHistoricoVazio() throws Exception {
        var resposta = mvc.perform(post("/api/tarefas").with(as(gerente))
                        .contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Java")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recomendacao").doesNotHaveJsonPath())
                .andReturn().getResponse();
        long tarefaId = objectMapper.readTree(resposta.getContentAsByteArray()).path("id").asLong();

        mvc.perform(put("/api/tarefas/{id}", tarefaId).param("gerarRecomendacao", "false")
                        .with(as(gerente)).contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Python")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recomendacao").doesNotHaveJsonPath());
        mvc.perform(get("/api/ia/tarefas/{id}/recomendacoes", tarefaId).with(as(gerente)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void solicitacaoRespeitaGerenciaProjetoAtivoEValidacao() throws Exception {
        long total = tarefas.count();
        mvc.perform(post("/api/tarefas").param("gerarRecomendacao", "true")
                        .with(as(membro)).contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Java")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/tarefas").param("gerarRecomendacao", "simples")
                        .with(as(gerente)).contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Java")))
                .andExpect(status().isBadRequest());
        projeto.setArquivado(true);
        projetos.saveAndFlush(projeto);
        mvc.perform(post("/api/tarefas").param("gerarRecomendacao", "true")
                        .with(as(gerente)).contentType(APPLICATION_JSON).content(tarefa(projeto.getId(), "Java")))
                .andExpect(status().isConflict());
        assertEquals(total, tarefas.count());
    }

    private String tarefa(Long projetoId, String tecnologia) {
        return """
                {"titulo":"Implementar serviço","conteudo":"Implementação do serviço",
                 "status":"PENDENTE","prioridade":"MEDIA","projetoId":%d,"tecnologias":["%s"]}
                """.formatted(projetoId, tecnologia);
    }

    private void cadastrarCompetencia(Long usuarioId, String tecnologia) throws Exception {
        mvc.perform(put("/api/usuarios/{id}/competencias", usuarioId).with(as(administrador))
                        .contentType(APPLICATION_JSON).content("""
                        {"competencias":[{"tecnologia":"%s","tipoAtividade":"Backend","nivel":5}]}
                        """.formatted(tecnologia)))
                .andExpect(status().isOk());
    }
}
