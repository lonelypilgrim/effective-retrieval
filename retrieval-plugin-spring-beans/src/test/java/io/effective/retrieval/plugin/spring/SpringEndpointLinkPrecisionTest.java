package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 338: the endpoint link copies the endpoint artifact's first evidence line, and used to reach
 * a hardcoded {@code 1} when the endpoint located none. {@code PARTIAL_LINE} signals approximation
 * within a located line — it still says a line was found, which is exactly what did not happen on the
 * fallback path.
 *
 * <p>These cells pin the member on both provenance branches; the fallback cell also pins the emitted
 * pair at {@code (1, 1)}, since the split must not move a served span (SC-010/RC-002).
 */
class SpringEndpointLinkPrecisionTest {

    private static final String FQCN = "com.acme.PatientController";
    private static final String SOURCE = "src/main/java/com/acme/PatientController.java";

    @Test
    void endpointWithALocatedLineDeclaresPartialLine() {
        Evidence evidence = linkEvidence(endpoint(5));

        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.lineStart()).isEqualTo(5);
        assertThat(evidence.lineEnd()).isEqualTo(5);
    }

    @Test
    void endpointWithNoLocatedLineDeclaresFileLevelAndStillEmitsTheHardcodedOne() {
        Evidence evidence = linkEvidence(endpoint(null));

        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        // Unchanged from the pre-338 behaviour: the placeholder 1 is still served. Only the claim
        // about it changed — PARTIAL_LINE would still assert that some line was located.
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    private static Evidence linkEvidence(Artifact endpoint) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(endpoint);
        artifacts.add(javaMethod());
        List<Diagnostic> diagnostics = new ArrayList<>();

        List<Link> links = new SpringEndpointLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        return links.getFirst().evidence().getFirst();
    }

    /**
     * An Artifact may never carry an empty evidence list, so the reachable "no located line" case is an
     * endpoint whose evidence exists but carries a null {@code lineStart}.
     */
    private static Artifact endpoint(Integer line) {
        Evidence evidence = new Evidence("spring-beans", SOURCE, line, line, "", "handler",
                Confidence.EXACT);
        return new Artifact("spring.endpoint:" + FQCN + "#save", "spring.endpoint", "root", "/patient",
                FQCN + "#save", "endpoint", "endpoint", SOURCE,
                Map.of("handlerType", FQCN, "handlerMethod", "save",
                        "urlPatterns", List.of("/patient"), "httpMethods", List.of("POST")),
                "spring-beans", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaMethod() {
        String qualified = FQCN + "#save(java.lang.String)";
        Evidence evidence = new Evidence("java-source", SOURCE, 6, 6, "", "method", Confidence.EXACT);
        return new Artifact("java.method:" + qualified, "java.method", "root", "save", qualified,
                "method", qualified, SOURCE, Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }
}
