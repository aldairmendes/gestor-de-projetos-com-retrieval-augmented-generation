package com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.controller;

import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.BaseIntegrationTest;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.AiUnavailableException;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.GeminiGateway;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.LanguageModel;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.RagDtos;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.VectorIndex;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:gestor_rag_context_tests;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
class RagContextIntegrationTest extends BaseIntegrationTest {
    @MockBean GeminiGateway provider;
    @MockBean VectorIndex index;

    @Test void teamWorkloadDatesAndConversationReachTheModel() throws Exception {
        tarefa.setResponsavel(membro);
        tarefa.setPrazo(LocalDate.now().minusDays(1));
        tarefas.saveAndFlush(tarefa);
        when(provider.embed(anyList(), anyBoolean())).thenThrow(new AiUnavailableException("sem embeddings"));
        when(provider.generate(anyString(), anyString(), anyString(), anyList())).thenReturn(
                new LanguageModel.Generation("gerente está sem tarefas abertas.", List.of("E" + projeto.getId())));

        String body = """
                {"pergunta":"quem está sem task?","historico":[
                  {"papel":"USUARIO","texto":"Quais tarefas existem?"},
                  {"papel":"ASSISTENTE","texto":"Existe a T1."}]}
                """;
        mvc.perform(post("/api/ia/consultar").param("projetoId", projeto.getId().toString())
                        .with(as(membro)).contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alternativa").value(false))
                .andExpect(jsonPath("$.fontes[0].id").value("E" + projeto.getId()));

        verify(provider).generate(
                argThat(instruction -> instruction.contains("Data de hoje: " + LocalDate.now())),
                argThat(context -> context.contains("Integrantes sem tarefas abertas: gerente (ID " + gerente.getId() + ")")
                        && context.contains("membro (ID " + membro.getId() + ")")
                        && context.contains("(atrasada)")
                        && !context.contains("@example.com")),
                eq("quem está sem task?"),
                argThat((List<RagDtos.Turno> turnos) -> turnos.size() == 2
                        && turnos.getFirst().papel() == RagDtos.Papel.USUARIO));
    }

    @Test void answerWithoutCitationsIsKeptInsteadOfFallingBack() throws Exception {
        when(provider.embed(anyList(), anyBoolean())).thenThrow(new AiUnavailableException("sem embeddings"));
        when(provider.generate(anyString(), anyString(), anyString(), anyList())).thenReturn(
                new LanguageModel.Generation("As fontes não informam o orçamento do projeto.", List.of()));

        mvc.perform(post("/api/ia/consultar").param("projetoId", projeto.getId().toString())
                        .with(as(membro)).contentType("application/json").content("{\"pergunta\":\"Qual é o orçamento?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alternativa").value(false))
                .andExpect(jsonPath("$.resposta").value("As fontes não informam o orçamento do projeto."))
                .andExpect(jsonPath("$.fontes").isEmpty())
                .andExpect(jsonPath("$.aviso").isNotEmpty());
    }
}
