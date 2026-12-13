package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 202 (FR-001..FR-007) — the incoming {@code references_entity} link
 * ({@code java.class → jpa.entity}, EXACT) that makes {@code impact jpa.entity:X} non-empty.
 *
 * <p>{@code maps_to} is the entity's only edge and points OUT (entity → table), so {@code impact}
 * (which follows INCOMING edges) is structurally always 0 dependents. This extractor mints an INCOMING
 * edge for each {@code java.class} that references an indexed entity's type as a MEMBER type — a field
 * type, a method return type, or a method parameter type (generics/arrays/varargs unwrapped). The
 * referencing class is the SOURCE/dependent; the entity is the TARGET/dependency.
 *
 * <p>Soundness (mirrors {@code SpringDataLinkExtractor}'s gate): {@code indexedEntityIds} is built from the
 * snapshot's {@code jpa.entity} artifacts; an edge is emitted ONLY when a resolved member-type FQCN is in
 * that set — never a dangling target, never a guess. The IMPORT LIST is the qualification aid, NOT the
 * membership signal: a bare unused import does not mint an edge (FR-001 v1 bound). Self-edges are skipped by
 * FQCN equality (an {@code @Entity} class's {@code jpa.entity:FQCN} and {@code java.class:FQCN} share the
 * FQCN). Edges are deduplicated to one per (referencing class, entity).
 */
public class JpaEntityUsageLinkExtractor implements LinkExtractor {

    static final String REFERENCES_ENTITY = "references_entity";
    private static final String PRODUCER = JpaEvidenceFactory.PRODUCER;

    @Override
    public List<Link> extract(LinkContext context) {
        // 1. Index the entity ids (the soundness gate) and map each entity FQCN -> its jpa.entity id.
        Set<String> indexedEntityIds = new HashSet<>();
        Set<String> indexedEntityFqcns = new HashSet<>();
        List<Artifact> javaClasses = new ArrayList<>();
        List<Artifact> javaMethods = new ArrayList<>();
        // owner FQCN -> java.field artifacts of that class (FIELD_TYPE references).
        Map<String, List<Artifact>> fieldsByOwner = new LinkedHashMap<>();
        // owner FQCN -> java.method artifacts of that class (RETURN_TYPE + PARAMETERS references).
        Map<String, List<Artifact>> methodsByOwner = new LinkedHashMap<>();

        for (Artifact artifact : context.artifacts()) {
            switch (artifact.kind()) {
                case "jpa.entity" -> {
                    indexedEntityIds.add(artifact.id());
                    indexedEntityFqcns.add(artifact.qualifiedName());
                }
                case "java.class" -> javaClasses.add(artifact);
                case "java.method" -> javaMethods.add(artifact);
                case "java.field" -> { /* bucketed below */ }
                default -> { /* ignore other kinds */ }
            }
        }
        if (indexedEntityIds.isEmpty()) {
            return List.of();
        }
        for (Artifact artifact : context.artifacts()) {
            if ("java.field".equals(artifact.kind())) {
                String owner = stringField(artifact, JavaArtifactFields.CONTAINING_TYPE);
                if (!owner.isBlank()) {
                    fieldsByOwner.computeIfAbsent(owner, key -> new ArrayList<>()).add(artifact);
                }
            }
        }
        for (Artifact method : javaMethods) {
            String owner = stringField(method, JavaArtifactFields.CONTAINING_TYPE);
            if (!owner.isBlank()) {
                methodsByOwner.computeIfAbsent(owner, key -> new ArrayList<>()).add(method);
            }
        }

        // 2. For each indexed java class, gather its member type refs, resolve, gate, dedup.
        List<Link> links = new ArrayList<>();
        Set<String> emittedPairs = new HashSet<>(); // "ownerFqcn\0entityId" dedup (FR-006).
        for (Artifact javaClass : javaClasses) {
            String ownerFqcn = javaClass.qualifiedName();
            if (ownerFqcn == null || ownerFqcn.isBlank()) {
                continue;
            }
            JpaTypeUsageResolver resolver = JpaTypeUsageResolver.forDeclaringClass(javaClass);

            // Member type references: field types (from java.field of this class) + each method's
            // return type and parameter types. The class artifact carries the import/package context.
            Set<String> referencedFqcns = new LinkedHashSet<>();
            for (Artifact field : fieldsByOwner.getOrDefault(ownerFqcn, List.of())) {
                referencedFqcns.addAll(resolver.candidateFqcns(
                        stringField(field, JavaArtifactFields.FIELD_TYPE)));
            }
            for (Artifact method : methodsByOwner.getOrDefault(ownerFqcn, List.of())) {
                referencedFqcns.addAll(resolver.candidateFqcns(
                        stringField(method, JavaArtifactFields.RETURN_TYPE)));
                for (String parameterType : parameterTypes(method)) {
                    referencedFqcns.addAll(resolver.candidateFqcns(parameterType));
                }
            }

            for (String referencedFqcn : referencedFqcns) {
                if (referencedFqcn.equals(ownerFqcn)) {
                    continue; // self-reference by FQCN (FR-005) — never a self-edge.
                }
                if (!indexedEntityFqcns.contains(referencedFqcn)) {
                    continue; // non-entity OR non-indexed entity FQCN (FR-003) — no dangling target.
                }
                String entityId = ArtifactIds.jpaEntity(referencedFqcn);
                if (!indexedEntityIds.contains(entityId)) {
                    continue; // defensive: id-form gate (should agree with the FQCN gate above).
                }
                if (!emittedPairs.add(ownerFqcn + "\0" + entityId)) {
                    continue; // already one edge for this (class, entity) pair (FR-006).
                }
                links.add(referencesEntityLink(javaClass, entityId, referencedFqcn));
            }
        }
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private Link referencesEntityLink(Artifact referencingClass, String entityId, String entityFqcn) {
        Evidence evidence = referencingClass.evidence().isEmpty()
                // EXACT confidence with FILE_LEVEL locality is coherent and deliberate: the reference is a
                // certain fact, but this fallback knows only the referencing class's file (feature 338).
                ? new Evidence(PRODUCER, referencingClass.sourceLocation(), null, null,
                        referencingClass.qualifiedName(),
                        "References JPA entity " + entityFqcn, Confidence.EXACT, EvidencePrecision.FILE_LEVEL)
                : referencingClass.evidence().get(0);
        return new Link(referencingClass.id() + ":" + REFERENCES_ENTITY + ":" + entityId,
                referencingClass.id(), entityId, REFERENCES_ENTITY, Confidence.EXACT,
                "Class " + referencingClass.qualifiedName() + " references JPA entity " + entityFqcn
                        + " as a member type", Map.of(), PRODUCER,
                referencingClass.generationId(), List.of(evidence));
    }

    private static List<String> parameterTypes(Artifact method) {
        Object value = method.fields().get(JavaArtifactFields.PARAMETERS);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> types = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof Map<?, ?> parameter) {
                Object type = parameter.get("type");
                if (type != null) {
                    types.add(String.valueOf(type));
                }
            }
        }
        return types;
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }
}
