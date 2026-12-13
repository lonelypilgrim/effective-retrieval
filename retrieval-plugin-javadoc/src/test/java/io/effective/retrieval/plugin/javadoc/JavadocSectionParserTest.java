package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage for the Jsoup section parser (research R2): FQN derivation (incl. nested types), the
 * class-description block, per-section method parse (anchor id → name+params, &lt;init&gt; skip,
 * unparseable best-effort), notes extraction (params/returns/throws), same-root reference capture
 * (external ignored), and the reference-FQN resolver.
 */
class JavadocSectionParserTest {

    private Document parseMatrixApi() throws Exception {
        Path api = JavadocTestSupport.MATRIX_ROOT.resolve("apidocs/org/example/matrix/Api.html");
        Parser parser = Parser.htmlParser().setTrackPosition(true);
        return Jsoup.parse(Files.readString(api), "", parser);
    }

    @Test
    void derivesDottedFqnAndSimpleName() throws Exception {
        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(parseMatrixApi());
        assertThat(outcome.status()).isEqualTo(JavadocSectionParser.Status.OK);
        assertThat(outcome.page().fqn()).isEqualTo("org.example.matrix.Api");
        assertThat(outcome.page().simpleName()).isEqualTo("Api");
        assertThat(outcome.page().classBody()).contains("matrix API surface");
    }

    @Test
    void derivesNestedTypeFqn() throws Exception {
        Path innerPage = JavadocTestSupport.MATRIX_ROOT.resolve(
                "apidocs/org/example/matrix/Outer.Inner.html");
        Parser parser = Parser.htmlParser().setTrackPosition(true);
        Document doc = Jsoup.parse(Files.readString(innerPage), "", parser);
        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(doc);
        assertThat(outcome.page().fqn()).isEqualTo("org.example.matrix.Outer.Inner");
    }

    @Test
    void parsesMethodSectionsSkippingConstructors() throws Exception {
        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(parseMatrixApi());
        // 12 section.detail ids include <init>(); the constructor is skipped → 11 method sections on Api.
        assertThat(outcome.page().methods()).extracting(JavadocSectionParser.MethodSection::anchorId)
                .doesNotContain("<init>()")
                .contains("greet(java.lang.String)", "save(java.util.List)", "describe()");
    }

    @Test
    void extractsParamsReturnsAndReferences() throws Exception {
        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(parseMatrixApi());
        JavadocSectionParser.MethodSection greet = outcome.page().methods().stream()
                .filter(m -> m.anchorId().equals("greet(java.lang.String)")).findFirst().orElseThrow();
        assertThat(greet.params()).contains("name");
        assertThat(greet.returns()).contains("greeting");
        assertThat(greet.parseable()).isTrue();
        assertThat(greet.line()).isEqualTo(217);

        // describe()'s same-root references include Patient + Outer; the external java.lang.String anchor
        // (class=external-link) is NOT captured.
        JavadocSectionParser.MethodSection describe = outcome.page().methods().stream()
                .filter(m -> m.anchorId().equals("describe()")).findFirst().orElseThrow();
        assertThat(describe.references()).contains("Patient.html", "Outer.html");
        assertThat(describe.references()).noneMatch(r -> r.toLowerCase(java.util.Locale.ROOT)
                .contains("string"));
    }

    @Test
    void untrackedSectionWithTrackedAncestorReportsApproximateLine() throws Exception {
        // Parse a real page with position tracking, then PROGRAMMATICALLY append a section.detail whose
        // element has NO source range (untracked) under the tracked <main>/<body>. lineOf must fall back
        // to the nearest tracked ancestor and lineExact must be FALSE (Evidence honesty).
        Document doc = parseMatrixApi();
        org.jsoup.nodes.Element host = doc.selectFirst("main");
        if (host == null) {
            host = doc.body();
        }
        org.jsoup.nodes.Element injected = host.appendElement("section").addClass("detail")
                .attr("id", "injectedUntracked(int)");
        injected.appendElement("div").addClass("block").text("Injected body.");

        // The injected element itself is untracked; its ancestor (host) IS tracked.
        assertThat(injected.sourceRange().isTracked()).isFalse();
        assertThat(host.sourceRange().isTracked()).isTrue();

        JavadocSectionParser.Outcome outcome = JavadocSectionParser.parse(doc);
        JavadocSectionParser.MethodSection injectedSection = outcome.page().methods().stream()
                .filter(m -> m.anchorId().equals("injectedUntracked(int)")).findFirst().orElseThrow();
        assertThat(injectedSection.lineExact()).isFalse();
        assertThat(injectedSection.line()).isEqualTo(host.sourceRange().start().lineNumber());

        // A normally-tracked section on the same page is exact at its own line (SC-004b complement).
        JavadocSectionParser.MethodSection greet = outcome.page().methods().stream()
                .filter(m -> m.anchorId().equals("greet(java.lang.String)")).findFirst().orElseThrow();
        assertThat(greet.lineExact()).isTrue();
        assertThat(greet.line()).isEqualTo(217);
    }

    @Test
    void resolveReferenceFqnHandlesRelativeAndDollarForms() {
        assertThat(JavadocSectionParser.resolveReferenceFqn("Patient.html", "org.example.matrix.Api"))
                .isEqualTo("org.example.matrix.Patient");
        assertThat(JavadocSectionParser.resolveReferenceFqn("Outer.Inner.html", "org.example.matrix.Api"))
                .isEqualTo("org.example.matrix.Outer.Inner");
        // a "../dep/OnlyDoc.html" climbs a package level.
        assertThat(JavadocSectionParser.resolveReferenceFqn("dep/OnlyDoc.html", "org.example.matrix.Api"))
                .isEqualTo("org.example.matrix.dep.OnlyDoc");
    }
}
