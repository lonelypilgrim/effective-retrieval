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
import java.util.Map;

/**
 * Feature 118 — emits the {@code same_method_as} sibling link from each {@code test.junit.method} to
 * its UNIQUE {@code java.method} sibling: the {@code java.method} whose {@code containingType} equals
 * the declaring FQN (defaulting to {@code testClass}) AND whose name equals the test method name. Resolved over the
 * extractor's OWN {@code context.artifacts()} (no graph access, no I/O, no new dependency), exactly as
 * {@link JUnitTestsLinkExtractor} resolves the {@code tests} link.
 *
 * <p>The bridge is necessary because the Java call graph hangs a test's outgoing {@code calls} off its
 * {@code java.method} sibling ({@code …Test#m()}), not the {@code test.junit.method} artifact
 * ({@code …Test#m}). The feature-113 {@code test-coverage} read model follows this edge to surface the
 * real call evidence (both directions).
 *
 * <p>Ambiguity is never a guess: {@code >1} candidate sibling (overloaded test methods sharing a name)
 * → NO link + a sampled {@link #AMBIGUOUS_DIAGNOSTIC} recording the candidate count. A test with
 * {@code 0} candidates (e.g. test Java source not indexed) → NO link + a sampled
 * {@link #MISSING_DIAGNOSTIC} so the precondition is visible rather than silent. Both diagnostics are
 * budget-sampled by THIS extractor (it has its own {@link LinkContext}).
 */
public class JUnitSiblingLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "same_method_as";
    static final String AMBIGUOUS_DIAGNOSTIC = "junit.ambiguous_sibling";
    static final String MISSING_DIAGNOSTIC = "junit.missing_sibling";
    private static final String PRODUCER = "tests-junit";
    private static final int DIAGNOSTIC_SAMPLE_LIMIT = 25;
    private static final String REASON =
            "JUnit test method bound to its java.method sibling by declaring class + method name";

    @Override
    public List<Link> extract(LinkContext context) {
        Map<String, List<Artifact>> siblingIndex = new LinkedHashMap<>();
        for (Artifact artifact : context.artifacts()) {
            if (!"java.method".equals(artifact.kind())) {
                continue;
            }
            String containingType = stringField(artifact, "containingType");
            if (containingType == null || artifact.name() == null) {
                continue;
            }
            siblingIndex.computeIfAbsent(containingType + "#" + artifact.name(), ignored -> new ArrayList<>())
                    .add(artifact);
        }
        context.budgetDiagnostics(AMBIGUOUS_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(MISSING_DIAGNOSTIC, DIAGNOSTIC_SAMPLE_LIMIT);
        List<Link> links = new ArrayList<>();
        for (Artifact test : context.artifacts()) {
            if (!"test.junit.method".equals(test.kind())) {
                continue;
            }
            boolean nested = test.fields().containsKey("declaringType");
            String testClass = stringField(test, nested ? "declaringType" : "testClass");
            if (testClass == null || test.name() == null) {
                continue;
            }
            List<Artifact> candidates = siblingIndex.getOrDefault(testClass + "#" + test.name(), List.of());
            if (candidates.size() == 1) {
                var sibling = candidates.getFirst();
                var edge = link(test, sibling);
                if (!nested || !test.evidence().isEmpty() && test.evidence().getFirst().lineStart() != null
                        && JUnitRetrievalPlugin.compatible(test, sibling, edge, test.evidence().getFirst().lineStart())) {
                    links.add(edge);
                } else {
                    context.emitBudgeted(missing(test));
                }
            } else if (candidates.size() > 1) {
                context.emitBudgeted(ambiguous(test, candidates.size()));
            } else {
                context.emitBudgeted(missing(test));
            }
        }
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private Link link(Artifact test, Artifact sibling) {
        List<Evidence> evidence = test.evidence().isEmpty() ? List.of() : List.of(test.evidence().get(0));
        return new Link(test.id() + ":" + LINK_TYPE + ":" + sibling.id(),
                test.id(), sibling.id(), LINK_TYPE, Confidence.EXACT,
                REASON, Map.of(), PRODUCER, test.generationId(), evidence);
    }

    private Diagnostic ambiguous(Artifact test, int candidates) {
        return new Diagnostic(AMBIGUOUS_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "Ambiguous java.method sibling for test " + test.qualifiedName()
                        + " (candidates=" + candidates + "); no same_method_as link emitted",
                List.of(test.id()), test.sourceLocation(), List.of(),
                "Disambiguate overloaded test method names; ambiguous siblings are skipped.",
                test.generationId(), PRODUCER,
                Map.of("test", test.id(), "candidates", candidates));
    }

    private Diagnostic missing(Artifact test) {
        return new Diagnostic(MISSING_DIAGNOSTIC, DiagnosticSeverity.INFO,
                "No java.method sibling indexed for test " + test.qualifiedName()
                        + "; sibling-mediated call coverage unavailable (test Java source may be unindexed)",
                List.of(test.id()), test.sourceLocation(), List.of(),
                "Index the test Java source roots (configure java.test or use a Maven layout) to enable "
                        + "call-evidence coverage.",
                test.generationId(), PRODUCER,
                Map.of("test", test.id()));
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value instanceof String text ? text : null;
    }
}
