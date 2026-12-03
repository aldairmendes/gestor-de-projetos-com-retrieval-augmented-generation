package com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag;

import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.model.*;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.model.enums.StatusTarefa;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.repository.ComentarioTarefaRepository;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.repository.CompetenciaRepository;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.repository.HistoricoTarefaRepository;
import com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.repository.QuadroRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.mendes15.gestor_de_projetos_com_retrieval_augmented_generation.rag.RagDtos.Fonte;

@Component
@RequiredArgsConstructor
public class ProjectContext {
    private static final int MAX_IDS = 30;
    private static final int RECENT_COMMENTS = 3;
    private static final int RECENT_EVENTS = 4;

    private final QuadroRepository quadros;
    private final ComentarioTarefaRepository comentarios;
    private final HistoricoTarefaRepository historico;
    private final CompetenciaRepository competencias;
    private final RagProperties properties;

    public record Snapshot(Projeto projeto, List<Tarefa> tarefas, Map<Long, String> nomes, List<Quadro> quadros,
                           Map<Long, ColunaQuadro> colunas, Map<Long, List<ComentarioTarefa>> comentarios,
                           Map<Long, List<HistoricoTarefa>> historico, Map<Long, List<Competencia>> competencias,
                           LocalDate hoje) {
        public String nome(Long usuarioId) {
            if (usuarioId == null) return "ninguém";
            String nome = nomes.get(usuarioId);
            return nome == null ? "usuário fora da equipe (ID " + usuarioId + ")" : nome + " (ID " + usuarioId + ")";
        }
    }

    public Snapshot snapshot(Projeto projeto, List<Tarefa> tarefas) {
        Map<Long, String> nomes = new LinkedHashMap<>();
        projeto.getEquipe().forEach(u -> nomes.put(u.getId(), u.getDisplayName()));
        tarefas.stream().map(Tarefa::getResponsavel).filter(Objects::nonNull)
                .forEach(u -> nomes.putIfAbsent(u.getId(), u.getDisplayName()));
        Set<Long> ids = tarefas.stream().map(Tarefa::getId).collect(Collectors.toSet());
        var comments = comentarios.findByTarefa_Projeto_IdOrderByIdAsc(projeto.getId()).stream()
                .filter(c -> ids.contains(c.getTarefa().getId()))
                .peek(c -> nomes.putIfAbsent(c.getAutor().getId(), c.getAutor().getDisplayName()))
                .collect(Collectors.groupingBy(c -> c.getTarefa().getId()));
        var events = historico.findByProjetoIdOrderByIdAsc(projeto.getId()).stream()
                .filter(h -> ids.contains(h.getTarefa().getId()))
                .collect(Collectors.groupingBy(h -> h.getTarefa().getId()));
        List<Quadro> boards = quadros.findByProjetoIdOrderByIdAsc(projeto.getId());
        Map<Long, ColunaQuadro> columns = boards.stream().flatMap(q -> q.getColunas().stream())
                .collect(Collectors.toMap(ColunaQuadro::getId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        var skills = competencias.findByUsuarioIdIn(projeto.getEquipe().stream().map(Usuario::getId).toList()).stream()
                .collect(Collectors.groupingBy(c -> c.getUsuario().getId()));
        return new Snapshot(projeto, tarefas, nomes, boards, columns, comments, events, skills, LocalDate.now());
    }

    public List<Fonte> sources(Snapshot s, String question) {
        List<Fonte> result = new ArrayList<>();
        result.add(overview(s));
        result.add(team(s));
        result.addAll(tasks(s, question));
        return result;
    }

    public Fonte overview(Snapshot s) {
        Projeto p = s.projeto();
        List<Tarefa> all = s.tarefas();
        List<Tarefa> open = all.stream().filter(ProjectContext::isOpen).toList();
        List<Tarefa> overdue = open.stream().filter(t -> isOverdue(t, s.hoje())).toList();
        List<Tarefa> dueSoon = open.stream().filter(t -> t.getPrazo() != null && !t.getPrazo().isBefore(s.hoje())
                && !t.getPrazo().isAfter(s.hoje().plusDays(7))).toList();
        List<Tarefa> unassigned = open.stream().filter(t -> t.getResponsavel() == null).toList();
        Map<StatusTarefa, List<Tarefa>> byStatus = all.stream()
                .collect(Collectors.groupingBy(Tarefa::getStatus, () -> new EnumMap<>(StatusTarefa.class), Collectors.toList()));
        StringBuilder text = new StringBuilder()
                .append("Projeto: ").append(p.getNome())
                .append(". Data de hoje: ").append(s.hoje())
                .append(". Arquivado: ").append(p.isArquivado() ? "sim" : "não")
                .append(". Gerente: ").append(p.getGerente() == null ? "não definido" : s.nome(p.getGerente().getId()))
                .append(". Total de tarefas: ").append(all.size())
                .append(". Contagem exata por status, que é a referência para perguntas de quantidade: ")
                .append(Arrays.stream(StatusTarefa.values()).map(st -> {
                    List<Tarefa> group = byStatus.getOrDefault(st, List.of());
                    return label(st) + " (status " + st.name() + "): " + group.size()
                            + (group.isEmpty() ? " (nenhuma)" : ids(group));
                }).collect(Collectors.joining("; ")))
                .append(". Tarefas abertas (status PENDENTE ou EM_ANDAMENTO): ").append(open.size())
                .append(". Atrasadas (prazo anterior a hoje e ainda abertas): ").append(overdue.size()).append(ids(overdue))
                .append(". Vencem nos próximos 7 dias: ").append(dueSoon.size()).append(ids(dueSoon))
                .append(". Abertas sem responsável: ").append(unassigned.size()).append(ids(unassigned)).append('.');
        for (Quadro quadro : s.quadros()) {
            text.append(" Quadro \"").append(quadro.getNome()).append("\", colunas em ordem: ")
                    .append(quadro.getColunas().stream().sorted(Comparator.comparingInt(ColunaQuadro::getPosicao))
                            .map(c -> c.getNome() + " (" + (c.getStatus() == null ? "sem status vinculado" : "status " + c.getStatus())
                                    + ", " + all.stream().filter(t -> c.equals(effectiveColumn(quadro, t))).count() + " tarefas exibidas)")
                            .collect(Collectors.joining("; ")))
                    .append('.');
        }
        text.append(" Descrição: ").append(RagService.limit(Objects.toString(p.getDescricao(), ""), 1000));
        return new Fonte("P" + p.getId(), "PROJETO", p.getId(), p.getNome(), null, text.toString(), 1);
    }

    public Fonte team(Snapshot s) {
        Projeto p = s.projeto();
        Map<Long, List<Tarefa>> byOwner = s.tarefas().stream().filter(t -> t.getResponsavel() != null)
                .collect(Collectors.groupingBy(t -> t.getResponsavel().getId()));
        List<Usuario> members = p.getEquipe().stream()
                .sorted(Comparator.comparing(u -> Objects.toString(u.getDisplayName(), ""), String.CASE_INSENSITIVE_ORDER))
                .toList();
        StringBuilder text = new StringBuilder("Equipe com ").append(members.size()).append(" integrantes.");
        List<String> withoutOpen = new ArrayList<>();
        List<String> withoutAny = new ArrayList<>();
        for (Usuario member : members) {
            List<Tarefa> owned = byOwner.getOrDefault(member.getId(), List.of());
            List<Tarefa> open = owned.stream().filter(ProjectContext::isOpen).toList();
            long done = owned.stream().filter(t -> t.getStatus() == StatusTarefa.CONCLUIDA).count();
            String name = s.nome(member.getId());
            if (open.isEmpty()) withoutOpen.add(name);
            if (owned.isEmpty()) withoutAny.add(name);
            text.append("\n- ").append(name);
            if (p.getGerente() != null && member.getId().equals(p.getGerente().getId())) text.append(", gerente do projeto");
            text.append(": ").append(open.size()).append(" tarefas abertas");
            if (!open.isEmpty()) text.append(" (").append(open.stream()
                    .map(t -> "T" + t.getId() + " \"" + RagService.limit(t.getTitulo(), 60) + "\" " + t.getStatus()
                            + (isOverdue(t, s.hoje()) ? " atrasada" : ""))
                    .collect(Collectors.joining(", "))).append(')');
            text.append(", ").append(done).append(" concluídas.");
            List<Competencia> skills = s.competencias().getOrDefault(member.getId(), List.of());
            text.append(" Competências: ").append(skills.isEmpty() ? "não cadastradas" : skills.stream()
                    .map(c -> c.getTecnologia() + "/" + c.getTipoAtividade() + " nível " + c.getNivel())
                    .collect(Collectors.joining("; "))).append('.');
        }
        text.append("\nIntegrantes sem tarefas abertas: ").append(withoutOpen.isEmpty() ? "nenhum" : String.join(", ", withoutOpen)).append('.');
        text.append("\nIntegrantes sem nenhuma tarefa atribuída: ").append(withoutAny.isEmpty() ? "nenhum" : String.join(", ", withoutAny)).append('.');
        return new Fonte("E" + p.getId(), "EQUIPE", p.getId(), "Equipe do projeto", null, text.toString(), 1);
    }

    public List<Fonte> tasks(Snapshot s, String question) {
        int max = Math.max(1, properties.getContextTasks());
        Map<Long, Double> scores = s.tarefas().stream().collect(Collectors.toMap(Tarefa::getId,
                t -> question == null ? 0 : RagService.similarity(question, RagService.taskText(t))));
        List<Tarefa> selected = s.tarefas();
        if (selected.size() > max) {
            selected = selected.stream().sorted(Comparator.<Tarefa>comparingDouble(t -> scores.get(t.getId())).reversed()
                            .thenComparing(t -> !isOpen(t))
                            .thenComparing(Tarefa::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                    .limit(max).toList();
        }
        return selected.stream().sorted(Comparator.comparing(Tarefa::getId))
                .map(t -> task(s, t, scores.get(t.getId()))).toList();
    }

    public Fonte task(Snapshot s, Tarefa t, double score) {
        StringBuilder text = new StringBuilder()
                .append("Tarefa T").append(t.getId()).append(": ").append(t.getTitulo())
                .append(". Status: ").append(t.getStatus())
                .append(". Coluna: ").append(columnName(s, t))
                .append(". Prioridade: ").append(t.getPrioridade())
                .append(". Complexidade: ").append(t.getComplexidade() == null ? "não informada" : t.getComplexidade())
                .append(". Prazo: ").append(t.getPrazo() == null ? "sem prazo" : t.getPrazo() + (isOverdue(t, s.hoje()) ? " (atrasada)" : ""))
                .append(". Responsável: ").append(t.getResponsavel() == null ? "sem responsável" : s.nome(t.getResponsavel().getId()))
                .append(". Tecnologias: ").append(t.getTecnologias() == null || t.getTecnologias().isEmpty() ? "nenhuma" : String.join(", ", t.getTecnologias()))
                .append(". Criada em: ").append(date(t.getCreatedAt()))
                .append(". Atualizada em: ").append(date(t.getUpdatedAt()))
                .append(". Descrição: ").append(RagService.limit(Objects.toString(t.getConteudo(), ""), 300))
                .append(". Requisitos: ").append(RagService.limit(Objects.toString(t.getRequisitos(), ""), 200)).append('.');
        List<ComentarioTarefa> comments = s.comentarios().getOrDefault(t.getId(), List.of());
        if (!comments.isEmpty()) text.append(" Comentários recentes: ").append(last(comments, RECENT_COMMENTS).stream()
                .map(c -> c.getCriadoEm().atZone(ZoneId.systemDefault()).toLocalDate() + " " + s.nome(c.getAutor().getId())
                        + ": \"" + RagService.limit(c.getTexto(), 200) + "\"")
                .collect(Collectors.joining(" | "))).append('.');
        List<HistoricoTarefa> events = s.historico().getOrDefault(t.getId(), List.of());
        if (!events.isEmpty()) text.append(" Histórico recente: ").append(last(events, RECENT_EVENTS).stream()
                .map(h -> (h.getCriadoEm() == null ? "" : h.getCriadoEm().atZone(ZoneId.systemDefault()).toLocalDate() + " ")
                        + h.getAcao() + " por " + s.nome(h.getAtorId()) + " (status naquele momento " + h.getStatus()
                        + ", responsável " + s.nome(h.getResponsavelId()) + ")")
                .collect(Collectors.joining(" | "))).append('.');
        return new Fonte("T" + t.getId(), "TAREFA", t.getId(), t.getTitulo(), null, RagService.limit(text.toString(), 1600), score);
    }

    public static boolean isOpen(Tarefa t) {
        return t.getStatus() != StatusTarefa.CONCLUIDA && t.getStatus() != StatusTarefa.CANCELADA;
    }

    public static boolean isOverdue(Tarefa t, LocalDate today) {
        return isOpen(t) && t.getPrazo() != null && t.getPrazo().isBefore(today);
    }

    private static Long columnId(Tarefa t) {
        return t.getColuna() == null ? null : t.getColuna().getId();
    }

    private static ColunaQuadro effectiveColumn(Quadro quadro, Tarefa t) {
        Long id = columnId(t);
        if (id != null) return quadro.getColunas().stream().filter(c -> id.equals(c.getId())).findFirst().orElse(null);
        return quadro.getColunas().stream().filter(c -> c.getStatus() == t.getStatus())
                .min(Comparator.comparingInt(ColunaQuadro::getPosicao)).orElse(null);
    }

    private static String columnName(Snapshot s, Tarefa t) {
        ColunaQuadro column = s.colunas().get(columnId(t));
        if (column == null) column = s.quadros().stream().map(q -> effectiveColumn(q, t)).filter(Objects::nonNull)
                .findFirst().orElse(null);
        return column == null ? "nenhuma" : column.getNome();
    }

    private static String label(StatusTarefa status) {
        return switch (status) {
            case PENDENTE -> "Pendentes";
            case EM_ANDAMENTO -> "Em andamento";
            case CONCLUIDA -> "Concluídas";
            case CANCELADA -> "Canceladas";
        };
    }

    private static String ids(List<Tarefa> tasks) {
        if (tasks.isEmpty()) return "";
        String list = tasks.stream().limit(MAX_IDS).map(t -> "T" + t.getId()).collect(Collectors.joining(", "));
        return " [" + list + (tasks.size() > MAX_IDS ? ", ..." : "") + "]";
    }

    private static String date(Date value) {
        return value == null ? "desconhecida" : value.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().toString();
    }

    private static <T> List<T> last(List<T> items, int count) {
        return items.subList(Math.max(0, items.size() - count), items.size());
    }
}
