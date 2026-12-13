package io.effective.retrieval.plugin.ofbiz.testdef;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Feature 259 lane (b) — mints a {@code tests} link (HEURISTIC) from each testdef-minted
 * {@code test.junit.method} source (attributed to suite class {@code X}) to the production code under
 * test, resolved by {@link TestdefNamingConvention} over the run's {@code context.artifacts()}.
 *
 * <p>Resolution mirrors {@code JUnitTestsLinkExtractor}: a unique {@code java.method} match wins
 * (EXACT-named method coverage is not attempted for a class-level suite, so the class fallback is the
 * normal path); otherwise a unique {@code java.class} target → HEURISTIC class link. No dangling links:
 * an external {@code class-name} ({@code X} not indexed) → {@code ofbiz.testdef.external_class}, no link;
 * an ambiguous target → {@code tests.production_target_unresolved}, no link; both also surface the
 * generic {@code tests.recall_incomplete} signal so the core caveat fires (FR-006).
 */
public final class OfbizTestdefLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "tests";
    static final String UNRESOLVED_DIAGNOSTIC = "tests.production_target_unresolved";
    static final String EXTERNAL_CLASS_DIAGNOSTIC = "ofbiz.testdef.external_class";
    static final String RECALL_INCOMPLETE_DIAGNOSTIC = "tests.recall_incomplete";
    private static final int DIAGNOSTIC_SAMPLE_LIMIT = 25;
    private static final String CLASS_REASON =
            "OFBiz testdef suite maps to production class (no unique method match)";

    @Override
    public List<Link> extract(LinkContext context) {
        Map<String, List<Artifact>> classIndex = new LinkedHashMap<>();
        Map<String, List<Artifact>> classByFqn = new LinkedHashMap<>();
        for (Artifact artifact : context.artifacts()) {
            if ("java.class".equals(artifact.kind()) && artifact.qualifiedName() != null) {
                classIndex.computeIfAbsent(simpleName(artifact.qualifiedName()).toLowerCase(Locale.ROOT),
                        ignored -> new ArrayList<>()).add(artifact);
                classByFqn.computeIfAbsent(artifact.qualifiedName(), ignored -> new ArrayList<>())
                        .add(artifact);
            }
        }
        // Activation gate: the testdef plugin produced no source artifacts → emit nothing.
        boolean anyTestdefSource = false;
        for (Artifact artifact : context.artifacts()) {
            if (isTestdefSource(artifact)) {
                anyTestdefSource = true;
                break;
            }
        }
        if (!anyTestdefSource) {
            return List.of();
        }

        context.budgetDiagnostics(UNRESOLVED_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(EXTERNAL_CLASS_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(RECALL_INCOMPLETE_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);

        List<Link> links = new ArrayList<>();
        for (Artifact source : context.artifacts()) {
            if (!isTestdefSource(source)) {
                continue;
            }
            String testClassFqn = stringField(source, "testClass");
            if (testClassFqn == null) {
                continue;
            }
            // The suite class X must itself be an indexed project class (no external class-name link).
            if (!classByFqn.containsKey(testClassFqn)
                    && classIndex.getOrDefault(simpleName(testClassFqn).toLowerCase(Locale.ROOT),
                            List.of()).isEmpty()) {
                context.emitBudgeted(externalClass(source, testClassFqn));
                context.emitBudgeted(recallIncomplete(source, testClassFqn, "external suite class"));
                continue;
            }
            String productionSimpleName =
                    TestdefNamingConvention.productionClassSimpleName(simpleName(testClassFqn));
            if (productionSimpleName == null) {
                continue; // suite class does not match a naming variant — no link, no diagnostic.
            }
            List<Artifact> classMatches =
                    classIndex.getOrDefault(productionSimpleName.toLowerCase(Locale.ROOT), List.of());
            if (classMatches.size() == 1) {
                links.add(link(source, classMatches.get(0)));
            } else {
                context.emitBudgeted(unresolved(source, productionSimpleName, classMatches.size()));
                context.emitBudgeted(recallIncomplete(source, testClassFqn,
                        classMatches.isEmpty() ? "no production target" : "ambiguous production target"));
            }
        }
        context.flushDiagnosticBudgets();
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private static boolean isTestdefSource(Artifact artifact) {
        return "test.junit.method".equals(artifact.kind())
                && OfbizTestdefRetrievalPlugin.PRODUCER.equals(artifact.producer());
    }

    private static Link link(Artifact source, Artifact target) {
        List<Evidence> evidence = source.evidence().isEmpty()
                ? List.of() : List.of(source.evidence().get(0));
        return new Link(source.id() + ":" + LINK_TYPE + ":" + target.id(),
                source.id(), target.id(), LINK_TYPE, Confidence.HEURISTIC, CLASS_REASON, Map.of(),
                OfbizTestdefRetrievalPlugin.PRODUCER, source.generationId(), evidence);
    }

    private static Diagnostic externalClass(Artifact source, String className) {
        return new Diagnostic(EXTERNAL_CLASS_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "OFBiz testdef suite references a class not indexed in the project: " + className,
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Index the suite class's source root, or remove the stale testdef reference.",
                source.generationId(), OfbizTestdefRetrievalPlugin.PRODUCER,
                Map.of("class", className, "suite", source.id()));
    }

    private static Diagnostic unresolved(Artifact source, String targetSimpleName, int candidates) {
        return new Diagnostic(UNRESOLVED_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "No unambiguous production class for OFBiz testdef suite " + source.qualifiedName()
                        + " (target " + targetSimpleName + ", candidates=" + candidates + ")",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Rename to the convention or index the production class; ambiguous matches are skipped.",
                source.generationId(), OfbizTestdefRetrievalPlugin.PRODUCER,
                Map.of("suite", source.id(), "target", targetSimpleName, "candidates", candidates));
    }

    private static Diagnostic recallIncomplete(Artifact source, String className, String reason) {
        return new Diagnostic(RECALL_INCOMPLETE_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "OFBiz testdef suite could not be fully linked (" + reason + "): " + className,
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Some test→code links may be missing; absence of a link is NEVER absence of a test.",
                source.generationId(), OfbizTestdefRetrievalPlugin.PRODUCER,
                Map.of("class", className, "reason", reason));
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value instanceof String text ? text : null;
    }

    private static String simpleName(String fqn) {
        if (fqn == null) {
            return "";
        }
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }
}
