package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T016 (SC-005, FR-020, research R6) — content-cap truncation observability via the bounds helper AND
 * through the artifact factory (the {@code contentTruncated} field + the EXACTLY-ONE
 * {@code javadoc.content_truncated} INFO diagnostic).
 */
class JavadocContentBoundsTest {

    @Test
    void underCapIsNotTruncated() {
        JavadocContentBounds.Bounded bounded = JavadocContentBounds.bound("short body", 100);
        assertThat(bounded.text()).isEqualTo("short body");
        assertThat(bounded.truncated()).isFalse();
    }

    @Test
    void overCapTruncatesToExactCapAndCollapsesWhitespace() {
        String raw = "aaaa   bbbb"; // collapses to "aaaa bbbb" (9 chars)
        JavadocContentBounds.Bounded bounded = JavadocContentBounds.bound(raw, 5);
        assertThat(bounded.text()).isEqualTo("aaaa "); // hard cut at 5
        assertThat(bounded.text().length()).isEqualTo(5);
        assertThat(bounded.truncated()).isTrue();
    }

    @Test
    void nullIsEmptyNonTruncated() {
        JavadocContentBounds.Bounded bounded = JavadocContentBounds.bound(null, 10);
        assertThat(bounded.text()).isEmpty();
        assertThat(bounded.truncated()).isFalse();
    }

    @Test
    void factoryEmitsExactlyOneContentTruncatedWhenMethodBodyExceedsCap() {
        // methodBodyCharCap=10 → the long method body truncates; class cap is generous.
        JavadocArtifactFactory factory = new JavadocArtifactFactory(5000, 10);
        String longBody = "This method body is definitely longer than ten characters.";
        JavadocSectionParser.MethodSection method = new JavadocSectionParser.MethodSection(
                "doIt()", "doIt", List.of(), true, longBody, "", "", "", 42, true, List.of());
        JavadocSectionParser.ParsedPage page = new JavadocSectionParser.ParsedPage(
                "p.T", "T", "Short class body.", false, 5, true, List.of(method), List.of());

        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = factory.build(page, "apidocs/p/T.html", diags::add);

        Artifact methodArtifact = artifacts.stream()
                .filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD)).findFirst().orElseThrow();
        assertThat(methodArtifact.fields().get("contentTruncated")).isEqualTo(true);
        assertThat(diags.stream().filter(d -> d.code().equals(JavadocDiagnosticCodes.CONTENT_TRUNCATED)))
                .hasSize(1);
    }

    @Test
    void factoryEmitsNoContentTruncatedWhenUnderCap() {
        JavadocArtifactFactory factory = new JavadocArtifactFactory(5000, 2000);
        JavadocSectionParser.MethodSection method = new JavadocSectionParser.MethodSection(
                "doIt()", "doIt", List.of(), true, "short", "", "", "", 42, true, List.of());
        JavadocSectionParser.ParsedPage page = new JavadocSectionParser.ParsedPage(
                "p.T", "T", "short", false, 5, true, List.of(method), List.of());

        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = factory.build(page, "apidocs/p/T.html", diags::add);

        Artifact methodArtifact = artifacts.stream()
                .filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD)).findFirst().orElseThrow();
        assertThat(methodArtifact.fields().get("contentTruncated")).isEqualTo(false);
        assertThat(diags).noneMatch(d -> d.code().equals(JavadocDiagnosticCodes.CONTENT_TRUNCATED));
    }
}
