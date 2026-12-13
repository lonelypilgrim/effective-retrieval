package io.effective.retrieval.plugin.junit;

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
 * Feature 067 / 110 — emits a {@code tests} link from a {@code test.junit.method} to the production code
 * it covers, resolved by {@link TestNamingConvention} over the extractor's OWN {@code context.artifacts()}
 * (no graph access, no I/O, no new dependency). Two confidence bands:
 *
 * <ul>
 *   <li><b>{@code EXACT}</b> — the test's derived {@code (simpleName#method)} matches EXACTLY ONE
 *       {@code java.method} (the precise method coverage).</li>
 *   <li><b>{@code HEURISTIC}</b> — 0 methods match (e.g. a BDD name like {@code shouldCreatePatient}) but
 *       the test class resolves to EXACTLY ONE production {@code java.class} (the class-level recall
 *       fallback, target {@code java.class}).</li>
 * </ul>
 *
 * <p>Exact precedence: the class fallback fires ONLY on a 0-method match, so a unique method never also
 * yields a class link (no double-link). Ambiguity is never a guess: {@code >1} methods (overload) OR
 * {@code >1} classes for the resolved simple name → NO link + a sampled
 * {@code tests.production_target_unresolved} diagnostic recording the candidate count. The genuinely-
 * unresolvable case (resolves to a simple name with neither a unique method nor a unique class) likewise
 * emits that diagnostic. Call-graph ({@code INFERRED}) inference is deferred out of v1 (the {@code calls}
 * pool is not exposed to a {@link LinkExtractor}).
 */
public class JUnitTestsLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "tests";
    static final String UNRESOLVED_DIAGNOSTIC = "tests.production_target_unresolved";
    private static final String PRODUCER = "tests-junit";
    private static final int DIAGNOSTIC_SAMPLE_LIMIT = 25;
    private static final String EXACT_REASON = "Test naming convention maps to production method";
    private static final String CLASS_FALLBACK_REASON =
            "Test naming convention maps to production class (no unique method match)";

    @Override
    public List<Link> extract(LinkContext context) {
        TestNamingConvention convention = TestNamingConvention.fromProfile(context.projectProfile());
        Map<String, List<Artifact>> methodIndex = new LinkedHashMap<>();
        Map<String, List<Artifact>> classIndex = new LinkedHashMap<>();
        for (Artifact artifact : context.artifacts()) {
            if ("java.method".equals(artifact.kind())) {
                String containingType = stringField(artifact, "containingType");
                if (containingType == null || artifact.name() == null) {
                    continue;
                }
                String key = simpleName(containingType).toLowerCase(Locale.ROOT) + "#" + artifact.name();
                methodIndex.computeIfAbsent(key, ignored -> new ArrayList<>()).add(artifact);
            } else if ("java.class".equals(artifact.kind()) && artifact.qualifiedName() != null) {
                String key = simpleName(artifact.qualifiedName()).toLowerCase(Locale.ROOT);
                classIndex.computeIfAbsent(key, ignored -> new ArrayList<>()).add(artifact);
            }
        }
        context.budgetDiagnostics(UNRESOLVED_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);
        List<Link> links = new ArrayList<>();
        for (Artifact test : context.artifacts()) {
            if (!"test.junit.method".equals(test.kind())) {
                continue;
            }
            String testClassFqn = stringField(test, "testClass");
            String productionSimpleName = convention.productionClassSimpleName(simpleName(testClassFqn));
            if (productionSimpleName == null) {
                continue; // test class does not match a test-naming variant — no link, no diagnostic
            }
            String productionMethod = convention.productionMethodName(test.name());
            String methodKey = productionSimpleName.toLowerCase(Locale.ROOT) + "#" + productionMethod;
            List<Artifact> methodMatches = methodIndex.getOrDefault(methodKey, List.of());
            if (methodMatches.size() == 1) {
                links.add(link(test, methodMatches.get(0), Confidence.EXACT, EXACT_REASON));
            } else if (methodMatches.isEmpty()) {
                List<Artifact> classMatches =
                        classIndex.getOrDefault(productionSimpleName.toLowerCase(Locale.ROOT), List.of());
                if (classMatches.size() == 1) {
                    links.add(link(test, classMatches.get(0), Confidence.HEURISTIC, CLASS_FALLBACK_REASON));
                } else {
                    context.emitBudgeted(unresolved(test, methodKey, classMatches.size()));
                }
            } else {
                context.emitBudgeted(unresolved(test, methodKey, methodMatches.size()));
            }
        }
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private Link link(Artifact test, Artifact target, Confidence confidence, String reason) {
        List<Evidence> evidence = test.evidence().isEmpty() ? List.of() : List.of(test.evidence().get(0));
        return new Link(test.id() + ":" + LINK_TYPE + ":" + target.id(),
                test.id(), target.id(), LINK_TYPE, confidence,
                reason, Map.of(),
                PRODUCER, test.generationId(), evidence);
    }

    private Diagnostic unresolved(Artifact test, String targetKey, int candidates) {
        return new Diagnostic(UNRESOLVED_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "No unambiguous production method for test " + test.qualifiedName()
                        + " (target " + targetKey + ", candidates=" + candidates + ")",
                List.of(test.id()), test.sourceLocation(), List.of(),
                "Rename to the convention or add the production method; ambiguous overloads are skipped.",
                test.generationId(), PRODUCER,
                Map.of("test", test.id(), "target", targetKey, "candidates", candidates));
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
