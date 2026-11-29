package com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.service;

import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.dto.TarefaResponseDTO;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.model.Tarefa;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.RecommendationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class GravacaoTarefaService {
    private final TarefaService tarefas;
    private final RecommendationService recomendacoes;

    public TarefaResponseDTO criar(Tarefa tarefa, Long colunaId, boolean gerarRecomendacao) {
        return incluirRecomendacao(tarefas.toResponseDTO(tarefas.save(tarefa, colunaId)), gerarRecomendacao);
    }

    public TarefaResponseDTO atualizar(Long id, Tarefa tarefa, Long colunaId, boolean gerarRecomendacao) {
        return incluirRecomendacao(tarefas.update(id, tarefa, colunaId), gerarRecomendacao);
    }

    private TarefaResponseDTO incluirRecomendacao(TarefaResponseDTO tarefa, boolean gerarRecomendacao) {
        if (gerarRecomendacao) {
            tarefa.setRecomendacao(recomendacoes.recommend(tarefa.getId()));
        }
        return tarefa;
    }
}
