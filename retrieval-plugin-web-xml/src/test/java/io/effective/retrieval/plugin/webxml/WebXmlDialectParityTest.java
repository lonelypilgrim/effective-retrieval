package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T014, US2) — jakarta / javaee / DTD dialects yield identical artifact ids (modulo path),
 * kinds, and fields. The parser matches LOCAL element names, so namespace URI and DTD era are irrelevant.
 */
class WebXmlDialectParityTest {

    private static final String REL = "WEB-INF/web.xml";

    @Test
    void jakartaJavaeeAndDtdDialectsProduceIdenticalArtifactShape() {
        Map<String, Map<String, Object>> jakarta = shape("webxml-jakarta/web.xml");
        Map<String, Map<String, Object>> javaee = shape("webxml-javaee/web.xml");
        Map<String, Map<String, Object>> dtd = shape("webxml-dtd/web.xml");

        // Identical kind+fields keyed by path-stripped id across all three dialects.
        assertThat(javaee).isEqualTo(jakarta);
        assertThat(dtd).isEqualTo(jakarta);
        // Sanity: the shape is non-trivial (servlet + filter + listener + 2 mappings).
        assertThat(jakarta).hasSize(5);
    }

    /**
     * Path-stripped id → {kind} + fields, the namespace/DTD-agnostic shape under comparison. The
     * {@code web.mapping} id embeds a 1-based line for FR-005 {@code /*}-disambiguation; that line is a
     * positional disambiguator, not a dialect-semantic field, so it is stripped (the three fixtures place
     * the DOCTYPE/namespace header on different lines). All non-line id components and every field MUST
     * still be identical across dialects.
     */
    private static Map<String, Map<String, Object>> shape(String resource) {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(resource, REL, diagnostics);
        return artifacts.stream().collect(Collectors.toMap(
                a -> stripLine(a).replace(REL, "<path>"),
                a -> {
                    var m = new java.util.LinkedHashMap<String, Object>(a.fields());
                    m.put("__kind", a.kind());
                    return m;
                }));
    }

    /** Strips the trailing {@code :<line>} disambiguator from a web.mapping id; other ids unchanged. */
    private static String stripLine(Artifact a) {
        if (!"web.mapping".equals(a.kind())) {
            return a.id();
        }
        return a.id().replaceFirst(":\\d+$", "");
    }
}
