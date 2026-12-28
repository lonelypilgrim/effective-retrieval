package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginIntegrationRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 067 — activates the tests-junit plugin via the {@link RetrievalPlugin} SPI (ServiceLoader).
 * Descriptor declares ONLY what is produced: the {@code test.junit.method} artifact kind, the
 * {@code tests} link type, the {@code tests.production_target_unresolved} diagnostic, and the
 * required dependency on the {@code java-source} plugin (whose {@code java.method} artifacts the
 * {@code tests} link resolves against).
 */
public class JUnitRetrievalPlugin implements RetrievalPlugin, io.effective.retrieval.core.api.plugin.TestIdentityProvider {
    @Override public boolean matches(Artifact test, Artifact method, Link link, int line, Set<String> annotations) {
        boolean nested = test.fields().containsKey("declaringType");
        if (!annotations.contains("org.junit.jupiter.api.Test") && !annotations.contains(
                nested ? "org.junit.jupiter.params.ParameterizedTest" : "org.junit.Test")) return false;
        return compatible(test, method, link, line);
    }

    static boolean compatible(Artifact test, Artifact method, Link link, int line) {
        Object declaring = test.fields().get("declaringType");
        String q = test.fields().getOrDefault("declaringType", test.fields().get("testClass")) + "#" + test.name();
        if (!(test.fields().get("testClass") instanceof String owner) || owner.isBlank()
                || declaring != null && (!(declaring instanceof String type) || !type.startsWith(owner + ".")
                    || !type.equals(method.fields().get("containingType")))
                || !test.id().equals(TEST_KIND+":"+q) || !q.equals(test.qualifiedName())
                || !test.producer().equals(DESCRIPTOR.id()) || !"artifacts-1".equals(test.generationId())
                || !"java-source".equals(method.producer()) || !test.generationId().equals(method.generationId())
                || !method.id().startsWith("java.method:"+q+"(") || !method.id().endsWith(")")
                || !method.id().equals("java.method:"+method.qualifiedName()) || !test.name().equals(method.name())
                || !Boolean.TRUE.equals(method.fields().get("testScope")) || test.sourceLocation()==null
                || !test.sourceLocation().equals(method.sourceLocation()) || test.evidence().size()!=1 || method.evidence().isEmpty()
                || !link.sourceId().equals(test.id()) || !link.targetId().equals(method.id())
                || !link.type().equals(JUnitSiblingLinkExtractor.LINK_TYPE) || !link.producer().equals(test.producer())
                || !link.generationId().equals(test.generationId()) || !link.evidence().equals(test.evidence())
                || link.confidence()!=io.effective.retrieval.core.api.model.Confidence.EXACT) return false;
        var e=test.evidence().getFirst();
        var java=method.evidence().getFirst();
        if (declaring != null && (!"java.method".equals(method.kind()) || !TEST_KIND.equals(test.kind())
                || method.evidence().stream().anyMatch(proof -> !method.producer().equals(proof.producer())
                    || !method.sourceLocation().equals(proof.sourcePath()) || proof.confidence()!=Confidence.EXACT
                    || proof.precision()!=EvidencePrecision.EXACT_RANGE || proof.lineStart()==null
                    || !proof.lineStart().equals(java.lineStart()) || !Objects.equals(proof.lineEnd(), e.lineEnd())))) return false;
        return line>0 && test.producer().equals(e.producer()) && test.sourceLocation().equals(e.sourcePath())
                && e.confidence()==link.confidence() && e.precision()==io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_RANGE
                && Integer.valueOf(line).equals(e.lineStart()) && java.lineStart()!=null && java.lineStart()<=line
                && e.lineEnd()!=null && e.lineEnd()>=line && e.lineEnd().equals(java.lineEnd());
    }


    private static final String TEST_KIND = "test.junit.method";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "tests-junit",
            "0.1.1",
            List.of(new PluginDependency("PLUGIN", "java-source", "", false,
                    "Resolve test → production method links against java.method artifacts")),
            List.of(),
            List.of(TEST_KIND),
            List.of(JUnitTestsLinkExtractor.LINK_TYPE, JUnitSiblingLinkExtractor.LINK_TYPE),
            // Feature 103: the artifact extractor now emits root-resolution diagnostics in addition to
            // the link extractor's pre-existing unresolved-target diagnostic.
            // Feature 118: the sibling extractor adds ambiguous/missing sibling diagnostics.
            List.of(JUnitTestsLinkExtractor.UNRESOLVED_DIAGNOSTIC,
                    JUnitExtractionDiagnosticCodes.TEST_ROOTS_EMPTY,
                    JUnitExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    JUnitExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                    JUnitExtractionDiagnosticCodes.PARSE_FAILED,
                    // Feature 259 lane (a): the recall-incompleteness signal (generic; the core caveat
                    // matches it without a framework name).
                    JUnitExtractionDiagnosticCodes.RECALL_INCOMPLETE,
                    JUnitSiblingLinkExtractor.AMBIGUOUS_DIAGNOSTIC,
                    JUnitSiblingLinkExtractor.MISSING_DIAGNOSTIC),
            // Feature 110: the tests link now declares TWO targets — the exact-method (java.method) band and
            // the class-level fallback (java.class) band — via a second PluginIntegrationRule for the same
            // link type (PluginIntegrationRule is single-targetKind).
            // Feature 118: the same_method_as sibling link (test.junit.method → java.method).
            List.of(new PluginIntegrationRule("test-to-production", TEST_KIND, "java.method",
                    JUnitTestsLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, ""),
                    new PluginIntegrationRule("test-to-production-class", TEST_KIND, "java.class",
                    JUnitTestsLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, ""),
                    new PluginIntegrationRule("test-to-sibling", TEST_KIND, "java.method",
                    JUnitSiblingLinkExtractor.LINK_TYPE, LinkExtractionScope.PROJECT_WIDE, "")),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of("test.model",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context::accepts; test artifacts derive from each test file's own content (the
                    // cross-file test→production join is a LINK extractor, re-link-all on the fast path).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100: tests-junit configSchema deferred — declares nothing in v1.
            List.of()
    );

    private final JUnitTestArtifactExtractor artifactExtractor = new JUnitTestArtifactExtractor();
    private final JUnitTestsLinkExtractor linkExtractor = new JUnitTestsLinkExtractor();
    private final JUnitSiblingLinkExtractor siblingLinkExtractor = new JUnitSiblingLinkExtractor();

    @Override
    public Set<String> receiptInputSuffixes() {
        return Set.of(".java");
    }

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(artifactExtractor::extract);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor, siblingLinkExtractor);
    }
}
