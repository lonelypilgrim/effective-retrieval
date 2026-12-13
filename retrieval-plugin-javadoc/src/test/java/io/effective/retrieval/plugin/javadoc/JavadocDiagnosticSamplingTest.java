package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T036 (SC-010, FR-023, RC-006) — a fixture firing &gt;10 documents_unresolved / documents_ambiguous /
 * reference_unresolved events is budget-sampled to EXACTLY 10 instances per ★ code (driven through the
 * plugin's linkExtractor which registers the budgets).
 */
class JavadocDiagnosticSamplingTest {

    private final JavadocRetrievalPlugin plugin = new JavadocRetrievalPlugin();

    private List<Diagnostic> runLinks(List<Artifact> artifacts) {
        LinkExtractor extractor = plugin.linkExtractors().get(0);
        LinkContext context = new LinkContext(null, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        extractor.extract(context);
        return context.diagnostics();
    }

    private static long count(List<Diagnostic> diags, String code) {
        return diags.stream().filter(d -> d.code().equals(code)).count();
    }

    private static Artifact javadocClass(String fqn, List<String> refs) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put(JavadocArtifactFactory.REFERENCE_FQNS, refs);
        Evidence e = new Evidence("javadoc", "apidocs/" + fqn + ".html", 5, 5, "", "r", Confidence.EXACT);
        return new Artifact("javadoc.class:" + fqn, "javadoc.class", "root", "n", fqn, "s", "t",
                "apidocs/" + fqn + ".html", fields, "javadoc", "g", List.of(e));
    }

    private static Artifact javadocMethod(String fqn, String name, String paramsCsv) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put("anchorId", name + "(" + paramsCsv + ")");
        fields.put(JavadocArtifactFactory.REFERENCE_FQNS, List.of());
        String qn = fqn + "#" + name + "(" + paramsCsv + ")";
        Evidence e = new Evidence("javadoc", "apidocs/" + fqn + ".html", 9, 9, "", "r", Confidence.EXACT);
        return new Artifact("javadoc.method:" + qn, "javadoc.method", "root", name, qn, "s", "t",
                "apidocs/" + fqn + ".html", fields, "javadoc", "g", List.of(e));
    }

    private static Artifact javaMethod(String qn) {
        Evidence e = new Evidence("java-source", "src/main/java/x.java", 1, 1, "", "r", Confidence.EXACT);
        return new Artifact("java.method:" + qn, "java.method", "root", "m", qn, "s", "t",
                "src/main/java/x.java", Map.of(), "java-source", "g", List.of(e));
    }

    @Test
    void documentsUnresolvedSampledToExactlyTen() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // javadoc.class with no java.class match → documents_unresolved.
            artifacts.add(javadocClass("p.Unres" + i, List.of()));
        }
        assertThat(count(runLinks(artifacts), JavadocDiagnosticCodes.DOCUMENTS_UNRESOLVED)).isEqualTo(10);
    }

    @Test
    void documentsAmbiguousSampledToExactlyTen() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String fqn = "p.Amb" + i;
            // javadoc method keys to run(Inner); two java.method overloads collapse to the same key.
            artifacts.add(javadocMethod(fqn, "run", "Inner"));
            artifacts.add(javaMethod(fqn + "#run(Outer.Inner)"));
            artifacts.add(javaMethod(fqn + "#run(Other.Inner)"));
        }
        assertThat(count(runLinks(artifacts), JavadocDiagnosticCodes.DOCUMENTS_AMBIGUOUS)).isEqualTo(10);
    }

    @Test
    void referenceUnresolvedSampledToExactlyTen() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // each javadoc.class references an absent target → reference_unresolved (and is itself
            // documents_unresolved, but we only assert the reference code here).
            artifacts.add(javadocClass("p.Ref" + i, List.of("p.Absent" + i)));
        }
        assertThat(count(runLinks(artifacts), JavadocDiagnosticCodes.REFERENCE_UNRESOLVED)).isEqualTo(10);
    }
}
