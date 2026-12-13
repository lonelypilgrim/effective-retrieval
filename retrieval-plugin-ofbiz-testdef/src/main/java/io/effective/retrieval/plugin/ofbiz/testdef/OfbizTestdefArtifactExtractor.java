package io.effective.retrieval.plugin.ofbiz.testdef;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 259 lane (b) — mints the testdef plugin's artifacts. For each discovered
 * {@code <junit-test-suite class-name="X"/>} it mints:
 *
 * <ul>
 *   <li>a {@code test.suite.junit} EVIDENCE artifact (R6) — one per suite file — carrying the file +
 *       element line, so the {@code ArtifactEvidenceCompletenessContractTest} ≥1-artifact-per-plugin rule
 *       is satisfied (the suite artifact is NEVER the {@code tests} edge source);</li>
 *   <li>a {@code test.junit.method} SOURCE artifact attributed to {@code X} (synthetic suite method) — the
 *       read-model-traversable source the {@code tests} edge originates from (binding topology, mirrors
 *       lane (a) R5).</li>
 * </ul>
 *
 * <p>Discovery-gated: no testdef XML → fully inert (zero artifacts, zero diagnostics). Malformed files →
 * {@code ofbiz.testdef.xml_parse_failure} WARN, skipped; the index is not aborted (FR-019).
 */
public final class OfbizTestdefArtifactExtractor implements ArtifactExtractor {

    static final String KIND_SUITE = "test.suite.junit";
    static final String KIND_TEST_METHOD = "test.junit.method";
    /** Stable synthetic method name for the testdef suite source (per class, so dedup collapses). */
    static final String SUITE_METHOD = "ofbizTestdefSuite";

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        OfbizTestdefDiscovery.TestdefModel model =
                OfbizTestdefDiscovery.discover(projectRoot, context::accepts);
        // Activation gate: empty discovery → fully inert.
        if (model.isEmpty()) {
            return List.of();
        }
        String generationId = generationId(context.projectProfile());
        List<Artifact> artifacts = new ArrayList<>();
        Set<String> mintedTestMethodIds = new LinkedHashSet<>();
        Set<String> mintedSuiteIds = new LinkedHashSet<>();

        for (OfbizTestdefDiscovery.SuiteReference reference : model.references()) {
            // Evidence-carrier suite artifact (one per file+line+class).
            Artifact suite = suiteArtifact(reference, generationId);
            if (mintedSuiteIds.add(suite.id())) {
                artifacts.add(suite);
            }
            // Read-model-traversable test.junit.method source attributed to X (synthetic suite method).
            Artifact source = testMethodSource(reference, generationId);
            if (mintedTestMethodIds.add(source.id())) {
                artifacts.add(source);
            }
        }
        for (OfbizTestdefDiscovery.ParseFailure failure : model.failures()) {
            context.emit(parseFailure(projectRoot, failure, generationId));
        }
        return List.copyOf(artifacts);
    }

    private static Artifact suiteArtifact(OfbizTestdefDiscovery.SuiteReference reference,
            String generationId) {
        String className = reference.className();
        // The id keeps the start tag's last line, a discriminator (feature 504 FR-006).
        String id = KIND_SUITE + ":" + className + "@" + reference.sourcePath() + ":" + reference.tagEndLine();
        Evidence evidence = reference.line() == reference.tagEndLine()
                ? new Evidence(OfbizTestdefRetrievalPlugin.PRODUCER, reference.sourcePath(),
                        reference.line(), reference.line(), "<junit-test-suite class-name=\"" + className + "\"/>",
                        "OFBiz testdef JUnit suite reference", Confidence.HEURISTIC,
                        EvidencePrecision.EXACT_LINE)
                : new Evidence(OfbizTestdefRetrievalPlugin.PRODUCER, reference.sourcePath(),
                        reference.line(), reference.tagEndLine(), "<junit-test-suite class-name=\"" + className + "\"/>",
                        "OFBiz testdef JUnit suite reference", Confidence.HEURISTIC,
                        EvidencePrecision.EXACT_RANGE);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("className", className);
        return new Artifact(id, KIND_SUITE, "root", simpleName(className),
                className, "OFBiz testdef JUnit suite " + className,
                className + " " + reference.sourcePath(), reference.sourcePath(),
                Map.copyOf(fields), OfbizTestdefRetrievalPlugin.PRODUCER, generationId, List.of(evidence));
    }

    private static Artifact testMethodSource(OfbizTestdefDiscovery.SuiteReference reference,
            String generationId) {
        String className = reference.className();
        String id = ArtifactIds.junitMethod(className, SUITE_METHOD);
        String qualifiedName = className + "#" + SUITE_METHOD;
        Evidence evidence = reference.line() == reference.tagEndLine()
                ? new Evidence(OfbizTestdefRetrievalPlugin.PRODUCER, reference.sourcePath(),
                        reference.line(), reference.line(), "<junit-test-suite class-name=\"" + className + "\"/>",
                        "OFBiz testdef suite method attributed to test class", Confidence.HEURISTIC,
                        EvidencePrecision.EXACT_LINE)
                : new Evidence(OfbizTestdefRetrievalPlugin.PRODUCER, reference.sourcePath(),
                        reference.line(), reference.tagEndLine(), "<junit-test-suite class-name=\"" + className + "\"/>",
                        "OFBiz testdef suite method attributed to test class", Confidence.HEURISTIC,
                        EvidencePrecision.EXACT_RANGE);
        return new Artifact(id, KIND_TEST_METHOD, "root", SUITE_METHOD, qualifiedName,
                "JUnit test " + qualifiedName, SUITE_METHOD + " " + qualifiedName, reference.sourcePath(),
                Map.of("testClass", className), OfbizTestdefRetrievalPlugin.PRODUCER, generationId,
                List.of(evidence));
    }

    private static Diagnostic parseFailure(Path projectRoot, OfbizTestdefDiscovery.ParseFailure failure,
            String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("path", failure.sourcePath());
        details.put("detail", failure.detail());
        return new Diagnostic(OfbizTestdefRetrievalPlugin.DIAG_XML_PARSE_FAILURE, DiagnosticSeverity.WARN,
                "Could not parse OFBiz testdef suite (" + failure.detail() + "): " + failure.sourcePath(),
                List.of(), failure.sourcePath(), List.of(),
                "Ensure the testdef file is well-formed <test-suite> XML.", generationId,
                OfbizTestdefRetrievalPlugin.PRODUCER, Map.copyOf(details));
    }

    static String generationId(ProjectProfile profile) {
        if (profile == null || profile.profileHash() == null || profile.profileHash().isBlank()) {
            return "artifacts-1";
        }
        return profile.profileHash();
    }

    private static String simpleName(String fqn) {
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }
}
