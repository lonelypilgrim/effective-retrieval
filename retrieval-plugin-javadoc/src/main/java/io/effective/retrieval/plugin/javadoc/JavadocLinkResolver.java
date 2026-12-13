package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Feature 160 (research R4, FR-009..016) — mints the EXACT {@code documents} links
 * ({@code javadoc.* → java.*}, unique-only by normalized lookup) and the INFERRED, validated, bounded,
 * cycle-guarded {@code javadoc.references} links ({@code javadoc.* → (javadoc.class | java.class)}).
 *
 * <p>Honesty invariants: NEVER a dangling/guessed EXACT link. Unique candidate → EXACT
 * {@code documents}; ≥2 same-key candidates → NO link + {@code javadoc.documents_ambiguous}; zero →
 * NO link + {@code javadoc.documents_unresolved}. References resolve by id against the index only —
 * NEVER a network fetch.
 */
final class JavadocLinkResolver {

    static final String PRODUCER = "javadoc";
    static final String LINK_DOCUMENTS = "documents";
    static final String LINK_REFERENCES = "javadoc.references";
    private static final String GENERATION_ID = "graph-1";

    private final int referenceCap;

    JavadocLinkResolver(int referenceCap) {
        this.referenceCap = referenceCap;
    }

    List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> budgetedSink) {
        JavadocJavaMethodIndex index = JavadocJavaMethodIndex.from(artifacts);
        Set<String> javadocClassFqns = new LinkedHashSet<>();
        Map<String, Artifact> javadocClassByFqn = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            if (JavadocArtifactFactory.KIND_CLASS.equals(a.kind())) {
                javadocClassFqns.add(a.qualifiedName());
                javadocClassByFqn.putIfAbsent(a.qualifiedName(), a);
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            String kind = artifact.kind();
            if (JavadocArtifactFactory.KIND_CLASS.equals(kind)) {
                documentsForClass(artifact, index, links, budgetedSink);
            } else if (JavadocArtifactFactory.KIND_METHOD.equals(kind)) {
                documentsForMethod(artifact, index, links, budgetedSink);
            }
            if (JavadocArtifactFactory.KIND_CLASS.equals(kind)
                    || JavadocArtifactFactory.KIND_METHOD.equals(kind)) {
                references(artifact, index, javadocClassByFqn, links, budgetedSink);
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    private void documentsForClass(Artifact javadocClass, JavadocJavaMethodIndex index,
            List<Link> links, Consumer<Diagnostic> sink) {
        Optional<Artifact> type = index.typeByFqn(javadocClass.qualifiedName());
        if (type.isPresent()) {
            links.add(documentsLink(javadocClass, type.get()));
        } else {
            sink.accept(documentsUnresolved(javadocClass, javadocClass.qualifiedName()));
        }
    }

    private void documentsForMethod(Artifact javadocMethod, JavadocJavaMethodIndex index,
            List<Link> links, Consumer<Diagnostic> sink) {
        String key = JavadocJavaMethodIndex.methodKeyFromQualifiedName(javadocMethod.qualifiedName());
        List<Artifact> candidates = index.methodsFor(key);
        if (candidates.size() == 1) {
            links.add(documentsLink(javadocMethod, candidates.get(0)));
        } else if (candidates.size() >= 2) {
            sink.accept(documentsAmbiguous(javadocMethod, key, candidates.size()));
        } else {
            sink.accept(documentsUnresolved(javadocMethod, javadocMethod.qualifiedName()));
        }
    }

    @SuppressWarnings("unchecked")
    private void references(Artifact source, JavadocJavaMethodIndex index,
            Map<String, Artifact> javadocClassByFqn, List<Link> links, Consumer<Diagnostic> sink) {
        Object raw = source.fields().get(JavadocArtifactFactory.REFERENCE_FQNS);
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        // De-dup (already de-duped at factory) + self-loop guard against the SOURCE'S OWN type FQN.
        String sourceTypeFqn = typeFqnOf(source);
        List<String> targets = new ArrayList<>();
        for (Object o : list) {
            String fqn = String.valueOf(o);
            if (!fqn.equals(sourceTypeFqn) && !targets.contains(fqn)) {
                targets.add(fqn);
            }
        }
        int minted = 0;
        int overflow = 0;
        for (String targetFqn : targets) {
            // Validate: javadoc.class preferred, else java.class (or interface/enum/record).
            String targetId = null;
            Artifact javadocClass = javadocClassByFqn.get(targetFqn);
            if (javadocClass != null) {
                targetId = javadocClass.id();
            } else {
                Optional<Artifact> javaType = index.typeByFqn(targetFqn);
                if (javaType.isPresent()) {
                    targetId = javaType.get().id();
                }
            }
            if (targetId == null) {
                sink.accept(referenceUnresolved(source, targetFqn));
                continue;
            }
            if (targetId.equals(source.id())) {
                continue; // no self-loop
            }
            if (minted >= referenceCap) {
                overflow++;
                continue;
            }
            links.add(referencesLink(source, targetId, targetFqn));
            minted++;
        }
        if (overflow > 0) {
            sink.accept(referencesTruncated(source, overflow));
        }
    }

    private static String typeFqnOf(Artifact javadocArtifact) {
        if (JavadocArtifactFactory.KIND_CLASS.equals(javadocArtifact.kind())) {
            return javadocArtifact.qualifiedName();
        }
        String qn = javadocArtifact.qualifiedName();
        int hash = qn.indexOf('#');
        return hash < 0 ? qn : qn.substring(0, hash);
    }

    private Link documentsLink(Artifact source, Artifact target) {
        int line = firstLine(source);
        String reason = "Javadoc " + source.kind() + " documents " + target.id();
        // Feature 338: the line is copied from the source javadoc artifact, whose own evidence is
        // PARTIAL_LINE (JavadocArtifactFactory records an approximate line). Copying does not make
        // an approximate line exact, so the precision propagates.
        Evidence evidence = new Evidence(PRODUCER, source.sourceLocation(), line, line, "", reason,
                Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
        String id = source.id() + ":" + LINK_DOCUMENTS + ":" + target.id();
        return new Link(id, source.id(), target.id(), LINK_DOCUMENTS, Confidence.EXACT, reason,
                Map.of(), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Link referencesLink(Artifact source, String targetId, String targetFqn) {
        int line = firstLine(source);
        String reason = "Javadoc reference (@see/@link) to " + targetFqn;
        // Feature 338: copied approximate line — see documentsLink above.
        Evidence evidence = new Evidence(PRODUCER, source.sourceLocation(), line, line, "", reason,
                Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE);
        String id = source.id() + ":" + LINK_REFERENCES + ":" + targetId;
        return new Link(id, source.id(), targetId, LINK_REFERENCES, Confidence.INFERRED, reason,
                Map.of(), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic documentsUnresolved(Artifact source, String unresolved) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("unresolved", unresolved);
        return new Diagnostic(JavadocDiagnosticCodes.DOCUMENTS_UNRESOLVED, DiagnosticSeverity.INFO,
                "No java.* match for " + source.id() + " (documentation for an un-indexed type/method).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Index the documented type's source, or ignore for external/dependency docs.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic documentsAmbiguous(Artifact source, String key, int candidateCount) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("erasedKey", key);
        details.put("candidateCount", candidateCount);
        return new Diagnostic(JavadocDiagnosticCodes.DOCUMENTS_AMBIGUOUS, DiagnosticSeverity.INFO,
                candidateCount + " java.method candidates collapse to the same erased key '" + key
                        + "'; no documents link minted (distinctiveness loss handled honestly).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Disambiguate overloads, or accept that the erased key cannot uniquely resolve.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic referenceUnresolved(Artifact source, String targetFqn) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("targetFqn", targetFqn);
        return new Diagnostic(JavadocDiagnosticCodes.REFERENCE_UNRESOLVED, DiagnosticSeverity.INFO,
                "Reference target " + targetFqn + " from " + source.id() + " is not in the index; no link.",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Index the referenced type's source/Javadoc, or ignore for external references.",
                GENERATION_ID, PRODUCER, details);
    }

    private Diagnostic referencesTruncated(Artifact source, int overflow) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("overflow", overflow);
        details.put("cap", referenceCap);
        return new Diagnostic(JavadocDiagnosticCodes.REFERENCES_TRUNCATED, DiagnosticSeverity.INFO,
                source.id() + " has more references than the cap " + referenceCap + "; " + overflow
                        + " dropped (retained set is deterministic).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Increase pluginSettings.javadoc.referenceCap if more references are needed.",
                GENERATION_ID, PRODUCER, details);
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
