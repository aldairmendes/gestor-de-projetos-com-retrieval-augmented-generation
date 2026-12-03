package com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag;

import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.exception.ResourceNotFoundException;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.model.Tarefa;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.model.enums.StatusTarefa;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.repository.TarefaRepository;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.security.AccessPolicy;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.service.ProjetoService;
import java.time.Instant;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

import static com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.RagDtos.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProjectInsights {
    private final ProjetoService projetos;
    private final TarefaRepository tarefas;
    private final AccessPolicy access;
    private final RagService rag;
    private final ProjectContext context;
    private final RagProperties properties;

    public Resposta description(Long tarefaId, String instruction) {
        Tarefa target = managedTask(tarefaId);
        List<Fonte> sources = taskContext(target);
        return rag.generate(instruction, "Escreva uma proposta de descrição para a tarefa T"
                + target.getId() + ". Preserve os requisitos existentes e indique lacunas nas fontes.", sources);
    }

    public Resposta dependencies(Long tarefaId) {
        Tarefa target = managedTask(tarefaId);
        var snapshot = context.snapshot(target.getProjeto(), tarefas.findByProjetoId(target.getProjeto().getId()));
        List<Fonte> sources = new ArrayList<>();
        sources.add(context.task(snapshot, target, 1));
        String terms = RagService.limit(target.getTitulo() + " " + target.getTecnologias() + " " + target.getRequisitos()
                + " " + target.getConteudo(), 4000);
        context.tasks(snapshot, terms).stream()
                .filter(f -> !f.id().equals(sources.getFirst().id()) && f.similaridade() > 0)
                .sorted(Comparator.comparingDouble(Fonte::similaridade).reversed().thenComparing(Fonte::id))
                .limit(12).forEach(sources::add);
        return rag.generate("Quais tarefas podem ser pré-requisitos desta tarefa?",
                "Avalie possíveis pré-requisitos da tarefa T" + tarefaId + ". Use apenas outras tarefas "
                        + "do projeto, cite os IDs e justifique cada sugestão com evidências.", sources);
    }

    public Resposta summary(Long projetoId, LocalDate inicio, LocalDate fim) {
        var project = projetos.findById(projetoId);
        access.requireManage(project);
        if ((inicio == null) != (fim == null) || inicio != null && inicio.isAfter(fim)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe um intervalo de datas válido.");
        }
        List<Tarefa> all = tarefas.findByProjetoId(projetoId);
        List<Tarefa> selected = inicio == null ? all : all.stream().filter(t -> t.getPrazo() != null
                && !t.getPrazo().isBefore(inicio) && !t.getPrazo().isAfter(fim)).toList();
        String question = inicio == null ? "Resuma o andamento do projeto."
                : "Resuma as tarefas com prazo entre " + inicio + " e " + fim + ", inclusive.";
        var snapshot = context.snapshot(project, selected);
        return rag.generate(question, "Use os totais da fonte do projeto e a distribuição da fonte de equipe. "
                + "Destaque o que foi concluído, o que está em andamento, tarefas atrasadas, tarefas sem responsável, "
                + "integrantes sem tarefas abertas e riscos, citando as tarefas pelo identificador.",
                context.sources(snapshot, question));
    }

    public Resposta bottlenecks(Long projetoId) {
        var project = projetos.findById(projetoId);
        access.requireManage(project);
        List<Tarefa> all = tarefas.findByProjetoId(projetoId);
        var snapshot = context.snapshot(project, all);
        List<Tarefa> open = all.stream().filter(ProjectContext::isOpen).toList();
        long staleDays = 7;
        var loads = open.stream().filter(t -> t.getResponsavel() != null)
                .collect(Collectors.groupingBy(t -> t.getResponsavel().getId(), TreeMap::new, Collectors.counting()));
        double average = (double) loads.values().stream().mapToLong(Long::longValue).sum()
                / Math.max(1, project.getEquipe().size());
        var overloaded = loads.entrySet().stream()
                .filter(entry -> entry.getValue() >= 3 && entry.getValue() > average * 1.5)
                .map(entry -> snapshot.nome(entry.getKey()) + " com " + entry.getValue() + " abertas")
                .toList();
        var idle = project.getEquipe().stream().filter(u -> !loads.containsKey(u.getId()))
                .map(u -> snapshot.nome(u.getId())).toList();
        var overdue = open.stream().filter(t -> ProjectContext.isOverdue(t, snapshot.hoje())).toList();
        var stale = open.stream().filter(t -> t.getStatus() == StatusTarefa.EM_ANDAMENTO && t.getUpdatedAt() != null
                && t.getUpdatedAt().toInstant().isBefore(Instant.now().minus(staleDays, ChronoUnit.DAYS))).toList();
        var unassigned = open.stream().filter(t -> t.getResponsavel() == null).toList();
        List<Fonte> sources = new ArrayList<>();
        sources.add(context.overview(snapshot));
        sources.add(context.team(snapshot));
        sources.add(new Fonte("G" + projetoId, "INDICADORES", projetoId, "Indicadores de gargalo", null,
                "Carga média de tarefas abertas por integrante: %.1f. Possível sobrecarga (mínimo 3 abertas e acima de 1,5 vez a média): %s. "
                        .formatted(average, overloaded.isEmpty() ? "ninguém" : String.join(", ", overloaded))
                        + "Integrantes sem tarefas abertas: " + (idle.isEmpty() ? "nenhum" : String.join(", ", idle)) + ". "
                        + "Atrasadas: " + overdue.size() + ids(overdue) + ". Em andamento sem atualização há mais de "
                        + staleDays + " dias: " + stale.size() + ids(stale) + ". Abertas sem responsável: "
                        + unassigned.size() + ids(unassigned) + ".", 1));
        Stream.of(overdue, stale, unassigned).flatMap(List::stream).distinct()
                .limit(properties.getContextTasks()).map(t -> context.task(snapshot, t, 1)).forEach(sources::add);
        return rag.generate("Quais gargalos estão indicados pelos dados deste projeto?",
                "Explique os indicadores e cite as evidências, mencionando os integrantes pelo nome. "
                        + "Trate sobrecarga, ociosidade e inatividade como sinais para revisão.", sources);
    }

    private static String ids(List<Tarefa> tasks) {
        return tasks.isEmpty() ? "" : " (" + tasks.stream().limit(30).map(t -> "T" + t.getId())
                .collect(Collectors.joining(", ")) + (tasks.size() > 30 ? ", ..." : "") + ")";
    }

    private Tarefa managedTask(Long id) {
        Tarefa task = tarefas.findById(id).orElseThrow(() -> new ResourceNotFoundException("Tarefa não encontrada."));
        access.requireManage(task.getProjeto());
        return task;
    }

    private List<Fonte> taskContext(Tarefa task) {
        String terms = task.getTitulo() + " " + task.getTecnologias() + " " + task.getRequisitos() + " " + task.getConteudo();
        List<Fonte> retrieved = rag.retrieve(task.getProjeto().getId(), RagService.limit(terms, 4000));
        String id = "T" + task.getId();
        List<Fonte> sources = new ArrayList<>();
        retrieved.stream().filter(f -> f.id().equals(id)).findFirst().ifPresent(sources::add);
        retrieved.stream().filter(f -> !f.id().equals(id)).forEach(sources::add);
        return sources;
    }
}
