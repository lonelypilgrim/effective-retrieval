package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Feature 154 (FR-007/FR-008, I-1) — derives the two repository links from the {@code LinkContext.artifacts()}
 * snapshot (which runs AFTER every artifact extractor, so it sees {@code springdata.repository},
 * {@code java.interface}, {@code java.method}, {@code jpa.entity} in one pass):
 *
 * <ul>
 *   <li>{@code repository_for_entity: springdata.repository → jpa.entity} (EXACT) when the resolved entity
 *       FQN is an indexed {@code jpa.entity}; else a budgeted honesty diagnostic + NO link.</li>
 *   <li>{@code queries_entity: repo java.method → jpa.entity} (EXACT) for each declared ABSTRACT interface
 *       method of a detected repository whose entity resolved-and-indexed. NORMATIVE "abstract" derivation
 *       (H-1): the {@code java.method}'s {@code containingType} is the repo interface AND its {@code modifiers}
 *       contains NEITHER {@code "default"} NOR {@code "static"}.</li>
 * </ul>
 *
 * <p>NEVER a guessed/HEURISTIC link: unresolved/unindexed/wildcard/ambiguous cases produce a diagnostic only.
 */
public class SpringDataLinkExtractor {

    static final String REPOSITORY_FOR_ENTITY = "repository_for_entity";
    static final String QUERIES_ENTITY = "queries_entity";
    private static final String PRODUCER = SpringDataDiagnosticCodes.PRODUCER;

    public List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> diagnosticSink) {
        Set<String> indexedEntityIds = new HashSet<>();
        List<Artifact> methods = new ArrayList<>();
        List<Artifact> repositories = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            switch (artifact.kind()) {
                case "jpa.entity" -> indexedEntityIds.add(artifact.id());
                case "java.method" -> methods.add(artifact);
                case "springdata.repository" -> repositories.add(artifact);
                default -> { /* ignore other kinds */ }
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact repository : repositories) {
            emitForRepository(repository, indexedEntityIds, methods, links, diagnosticSink);
        }
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private void emitForRepository(Artifact repository, Set<String> indexedEntityIds, List<Artifact> methods,
            List<Link> links, Consumer<Diagnostic> diagnosticSink) {
        String entityFqn = String.valueOf(repository.fields().getOrDefault("entityType", ""));
        if (entityFqn.isBlank()) {
            // Unresolved at the hierarchy/entity stage; the extractor recorded WHICH code applies.
            diagnosticSink.accept(diagnostic(unresolvedReason(repository), repository,
                    "Spring Data repository entity is unresolved: " + repository.qualifiedName()));
            return;
        }
        String entityId = ArtifactIds.jpaEntity(entityFqn);
        if (!indexedEntityIds.contains(entityId)) {
            // Resolved to an FQN but the entity is not an indexed jpa.entity (Position 5 honesty).
            diagnosticSink.accept(diagnostic(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED, repository,
                    "Spring Data repository entity is not an indexed jpa.entity: " + entityFqn));
            return;
        }

        Evidence repoEvidence = repository.evidence().get(0);
        links.add(new Link(repository.id() + ":" + REPOSITORY_FOR_ENTITY + ":" + entityId,
                repository.id(), entityId, REPOSITORY_FOR_ENTITY, Confidence.EXACT,
                "Spring Data repository for entity " + entityFqn, Map.of(), PRODUCER,
                repository.generationId(), List.of(repoEvidence)));

        // queries_entity: each declared ABSTRACT method of the repository interface (H-1).
        String repoInterfaceFqn = repository.qualifiedName();
        for (Artifact method : methods) {
            if (!repoInterfaceFqn.equals(method.fields().get("containingType")) || !isAbstract(method)) {
                continue;
            }
            Evidence methodEvidence = method.evidence().isEmpty() ? repoEvidence : method.evidence().get(0);
            links.add(new Link(method.id() + ":" + QUERIES_ENTITY + ":" + entityId,
                    method.id(), entityId, QUERIES_ENTITY, Confidence.EXACT,
                    "Spring Data repository method queries entity " + entityFqn, Map.of(), PRODUCER,
                    method.generationId(), List.of(methodEvidence)));
        }
    }

    /**
     * H-1: there is NO positive {@code abstract}/{@code hasBody} field. A repo method is abstract (eligible)
     * iff its {@code modifiers} contains NEITHER {@code "default"} NOR {@code "static"} (those keywords mark a
     * bodied method, which may run arbitrary logic — an EXACT link would be a false-EXACT).
     */
    private static boolean isAbstract(Artifact method) {
        Object modifiers = method.fields().get("modifiers");
        if (!(modifiers instanceof List<?> list)) {
            return true; // no modifiers at all → an abstract interface method
        }
        return !list.contains("default") && !list.contains("static");
    }

    private static String unresolvedReason(Artifact repository) {
        Object reason = repository.fields().get("unresolvedReason");
        return reason instanceof String code ? code : SpringDataDiagnosticCodes.ENTITY_UNRESOLVED;
    }

    private static Diagnostic diagnostic(String code, Artifact repository, String message) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, message, List.of(repository.id()),
                repository.sourceLocation(), List.of(),
                "Index the entity as a jpa.entity, or use an explicit (non-wildcard, unambiguous) import.",
                repository.generationId(), PRODUCER,
                Map.of("repository", repository.qualifiedName()));
    }
}
