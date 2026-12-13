package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T027, US3/FR-011) — {@code spring.endpoint → java.method} EXACT (unique signature),
 * EXACT+WARN (overload pick), INFERRED {@code java.class} fallback (zero methods), INFO unresolved.
 */
class SpringEndpointLinkExtractorTest {

    private static final String FQCN = "com.acme.PatientController";

    @Test
    void exactLinkToUniqueHandlerMethodSignature() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(endpoint("save"));
        artifacts.add(javaMethod(FQCN, "save", "java.lang.String"));
        artifacts.add(javaClass(FQCN));

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SpringEndpointLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.type()).isEqualTo("spring.endpoint.handled_by");
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(link.targetId()).isEqualTo("java.method:" + FQCN + "#save(java.lang.String)");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void overloadedHandlerMethodsPickLexicographicallySmallestExactAndWarn() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(endpoint("save"));
        artifacts.add(javaMethod(FQCN, "save", "java.lang.String"));
        artifacts.add(javaMethod(FQCN, "save", "com.acme.Order"));

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SpringEndpointLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.EXACT);
        // 'com.acme.Order' sorts before 'java.lang.String' lexicographically on the full id.
        assertThat(links.get(0).targetId()).isEqualTo("java.method:" + FQCN + "#save(com.acme.Order)");
        List<Diagnostic> ambiguous = diagnostics.stream()
                .filter(d -> SpringEndpointLinkExtractor.DIAGNOSTIC_AMBIGUOUS.equals(d.code()))
                .toList();
        assertThat(ambiguous).hasSize(1);
        assertThat(ambiguous.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void inferredJavaClassFallbackWhenNoMethodResolvesNeverWrongSignatureExact() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(endpoint("save"));
        // No java.method named 'save'; only the class is indexed.
        artifacts.add(javaClass(FQCN));

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SpringEndpointLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(links.get(0).targetId()).isEqualTo("java.class:" + FQCN);
        // Never a wrong-signature EXACT link.
        assertThat(links).noneMatch(l -> l.confidence() == Confidence.EXACT);
    }

    @Test
    void unresolvedEmitsInfoAndNoLinkWhenNeitherMethodNorClassIndexed() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(endpoint("save"));

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SpringEndpointLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).isEmpty();
        List<Diagnostic> unresolved = diagnostics.stream()
                .filter(d -> SpringEndpointLinkExtractor.DIAGNOSTIC_UNRESOLVED.equals(d.code()))
                .toList();
        assertThat(unresolved).hasSize(1);
        assertThat(unresolved.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    private static Artifact endpoint(String methodName) {
        Evidence evidence = new Evidence("spring-beans", "src/main/java/C.java", 5, 7, "", "handler",
                Confidence.EXACT);
        return new Artifact("spring.endpoint:" + FQCN + "#" + methodName, "spring.endpoint", "root",
                "/patient", FQCN + "#" + methodName, "endpoint", "endpoint",
                "src/main/java/C.java",
                Map.of("handlerType", FQCN, "handlerMethod", methodName,
                        "urlPatterns", List.of("/patient"), "httpMethods", List.of("POST")),
                "spring-beans", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaMethod(String fqcn, String name, String paramType) {
        String id = "java.method:" + fqcn + "#" + name + "(" + paramType + ")";
        String qualified = fqcn + "#" + name + "(" + paramType + ")";
        Evidence evidence = new Evidence("java-source", "src/main/java/C.java", 6, 6, "", "method",
                Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qualified, "method", qualified,
                "src/main/java/C.java", Map.of(), "java-source", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaClass(String fqcn) {
        Evidence evidence = new Evidence("java-source", "src/main/java/C.java", 4, 8, "", "class",
                Confidence.EXACT);
        return new Artifact("java.class:" + fqcn, "java.class", "root", "C", fqcn, "class", fqcn,
                "src/main/java/C.java", Map.of(), "java-source", "artifacts-1", List.of(evidence));
    }
}
