package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 060 (C4 fix) — emits {@code class.implements_statement} links from
 * {@code java.class:<FQN>} to every {@code mybatis.statement} whose
 * {@code namespace} field equals {@code <FQN>}.
 *
 * <p>Closes the chain bridge between {@code spring.bean(dao) → … →
 * mybatis.statement} that no production-side linker emitted prior to 060.
 * The MyBatis mapper namespace identifies the DAO/mapper interface FQN;
 * spring-beans already emits {@code configured_as} from bean → java.class,
 * so this link completes the path through {@code java.class}.
 *
 * <p>Resolution:
 * <ul>
 *   <li>For each {@code mybatis.statement} artifact, resolve
 *       {@code namespace = artifact.fields().get("namespace")}.</li>
 *   <li>Compute {@code javaClassId = ArtifactIds.javaClass(namespace)}.</li>
 *   <li>If the {@code LinkContext.artifacts()} contains an artifact with that
 *       id (case-sensitive exact FQN match), emit one EXACT link.</li>
 *   <li>If no such {@code java.class} exists, emit one
 *       {@code mybatis.class_unresolved} (INFO) diagnostic carrying the
 *       unresolved FQN.</li>
 * </ul>
 */
public final class ClassImplementsStatementLinkExtractor {

    public static final String PRODUCER = "mybatis";
    public static final String LINK_TYPE = "class.implements_statement";
    public static final String DIAGNOSTIC_UNRESOLVED = "mybatis.class_unresolved";

    private static final String STATEMENT_KIND = "mybatis.statement";
    private static final String JAVA_CLASS_KIND = "java.class";
    // A MyBatis mapper namespace is, in the overwhelming common case, a Java INTERFACE; resolve both kinds so
    // the binding link is emitted on a real corpus (a mapper interface is indexed as java.interface, not
    // java.class).
    private static final String JAVA_INTERFACE_KIND = "java.interface";
    private static final String GENERATION_ID = "graph-1";

    public List<Link> extract(LinkContext context, Consumer<Diagnostic> sink) {
        // Build O(1) lookup: java.class / java.interface id → Artifact (case-sensitive).
        Map<String, Artifact> javaTypesById = new LinkedHashMap<>();
        for (Artifact a : context.artifacts()) {
            if (JAVA_CLASS_KIND.equals(a.kind()) || JAVA_INTERFACE_KIND.equals(a.kind())) {
                javaTypesById.put(a.id(), a);
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact statement : context.artifacts()) {
            if (!STATEMENT_KIND.equals(statement.kind())) continue;
            Object namespaceRaw = statement.fields().getOrDefault("mybatis.declaringType",
                    statement.fields().get("namespace"));
            if (namespaceRaw == null) continue;
            String namespace = namespaceRaw.toString();
            if (namespace.isBlank()) continue;

            // Resolve the namespace to the mapper type: a java.interface (common) OR a java.class (DAO impl).
            String javaInterfaceId = ArtifactIds.javaInterface(namespace);
            String javaClassId = ArtifactIds.javaClass(namespace);
            String targetTypeId = javaTypesById.containsKey(javaInterfaceId) ? javaInterfaceId
                    : (javaTypesById.containsKey(javaClassId) ? javaClassId : null);
            if (targetTypeId != null) {
                Evidence evidence = mapperEvidence(statement);
                Map<String, Object> fields = Map.of();
                String linkId = targetTypeId + ":" + LINK_TYPE + ":" + statement.id();
                links.add(new Link(linkId, targetTypeId, statement.id(), LINK_TYPE,
                        Confidence.EXACT,
                        "MyBatis mapper namespace identifies the DAO/mapper interface",
                        fields, PRODUCER, GENERATION_ID, List.of(evidence)));
            } else {
                sink.accept(unresolvedDiagnostic(statement, namespace));
            }
        }
        return links;
    }

    private static Evidence mapperEvidence(Artifact statement) {
        Object declaringPath = statement.fields().get("mybatis.declaringPath");
        if (declaringPath instanceof String path) {
            var declared = statement.evidence().stream().filter(e -> path.equals(e.sourcePath())).findFirst();
            if (declared.isPresent()) {
                Evidence evidence = declared.orElseThrow();
                return new Evidence(PRODUCER, path, evidence.lineStart(), evidence.lineEnd(), "",
                        "MyBatis mapper method declares this mapped statement",
                        Confidence.EXACT, evidence.precision());
            }
        }
        // Reuse the statement's own evidence path; ideally we'd cite the
        // <mapper namespace="..."> element line specifically, but the statement
        // already carries an evidence record pointing into the same XML.
        if (statement.evidence() == null || statement.evidence().isEmpty()) {
            // Feature 338: (1, 1) is a whole-file placeholder — the statement carried no evidence to
            // borrow a line from, so nothing finer than the mapper's path is known here.
            return new Evidence(PRODUCER, statement.sourceLocation(), 1, 1, "",
                    "MyBatis mapper namespace identifies the DAO/mapper interface",
                    Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        }
        Evidence first = statement.evidence().get(0);
        int line = first.lineStart() == null ? 1 : first.lineStart();
        // Feature 338: the borrowed line points at the STATEMENT element, while the fact recorded is
        // the <mapper namespace="..."> declaration — a nearest line the fact extends beyond.
        return new Evidence(PRODUCER, statement.sourceLocation(), line, line, "",
                "MyBatis mapper namespace identifies the DAO/mapper interface",
                Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
    }

    private static Diagnostic unresolvedDiagnostic(Artifact statement, String namespace) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("statementId", statement.id());
        details.put("unresolvedNamespace", namespace);
        return new Diagnostic(DIAGNOSTIC_UNRESOLVED, DiagnosticSeverity.INFO,
                "MyBatis mapper namespace " + namespace + " has no matching java.class on the indexed source roots.",
                List.of(statement.id()), statement.sourceLocation(), List.of(),
                "Verify that the <mapper namespace> value corresponds to a Java class on the indexed source roots.",
                GENERATION_ID, PRODUCER, details);
    }
}
