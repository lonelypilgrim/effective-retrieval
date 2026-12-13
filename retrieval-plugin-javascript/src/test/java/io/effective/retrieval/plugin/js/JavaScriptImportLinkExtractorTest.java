package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JavaScriptImportLinkExtractorTest {

    private final JavaScriptImportLinkExtractor extractor = new JavaScriptImportLinkExtractor();

    @Test
    void relativeImportResolvesToJsFileWithInferredEvidence() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./b.js", 1, "es6")));
        Artifact b = jsFile("web/js/b.js", List.of());

        List<Link> links = extractor.extract(List.of(a, b), d -> {});

        assertThat(links).hasSize(1);
        Link l = links.get(0);
        assertThat(l.type()).isEqualTo("js.imports");
        assertThat(l.sourceId()).isEqualTo("js.file:web/js/a.js");
        assertThat(l.targetId()).isEqualTo("js.file:web/js/b.js");
        assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(l.evidence().get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(l.evidence().get(0).lineStart()).isEqualTo(1);
        assertThat(l.fields()).containsEntry("specifier", "./b.js").containsEntry("resolved", "web/js/b.js");
    }

    @Test
    void extensionlessSpecifierResolvesViaExtensionOrder() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./util", 2, "es6")));
        Artifact util = jsFile("web/js/util.js", List.of());

        assertThat(extractor.extract(List.of(a, util), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:web/js/util.js");
    }

    @Test
    void directorySpecifierResolvesToIndex() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./dir", 1, "es6")));
        Artifact idx = jsFile("web/js/dir/index.js", List.of());

        assertThat(extractor.extract(List.of(a, idx), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:web/js/dir/index.js");
    }

    @Test
    void parentRelativeSpecifierResolves() {
        Artifact a = jsFile("web/js/sub/a.js", List.of(mod("../shared.js", 1, "es6")));
        Artifact shared = jsFile("web/js/shared.js", List.of());

        assertThat(extractor.extract(List.of(a, shared), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:web/js/shared.js");
    }

    @Test
    void requireAndDynamicImportSpecifiersResolve() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./b", 1, "require"), mod("./c", 2, "dynamic")));
        Artifact b = jsFile("web/js/b.js", List.of());
        Artifact c = jsFile("web/js/c.js", List.of());

        assertThat(extractor.extract(List.of(a, b, c), d -> {}))
                .extracting(Link::targetId)
                .containsExactlyInAnyOrder("js.file:web/js/b.js", "js.file:web/js/c.js");
    }

    @Test
    void bareSpecifierEmitsNoLinkAndNoDiagnostic() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("react", 1, "es6"), mod("@scope/pkg", 2, "es6")));
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(extractor.extract(List.of(a), sink::add)).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void nonJsAssetRelativeImportSkippedSilently() {
        Artifact a = jsFile("web/js/a.js",
                List.of(mod("./styles.css", 1, "es6"), mod("./logo.svg", 2, "es6"), mod("./data.json", 3, "es6")));
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(extractor.extract(List.of(a), sink::add)).isEmpty();
        assertThat(sink).isEmpty(); // assets are not "unresolved" — silently skipped
    }

    @Test
    void unresolvedJsRelativeImportEmitsInfoDiagnostic() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./missing", 7, "es6")));
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(extractor.extract(List.of(a), sink::add)).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("javascript.import_unresolved");
        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(sink.get(0).details()).containsEntry("specifier", "./missing");
    }

    @Test
    void selfImportSkippedWithoutDiagnostic() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./a.js", 1, "es6")));
        List<Diagnostic> sink = new ArrayList<>();

        assertThat(extractor.extract(List.of(a), sink::add)).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void extensionOrderDeterminesResolutionWhenMultipleCandidatesExist() {
        // FAMILY order is .js before .ts, so ./util resolves to util.js when both exist.
        Artifact a = jsFile("web/js/a.js", List.of(mod("./util", 1, "es6")));
        Artifact js = jsFile("web/js/util.js", List.of());
        Artifact ts = jsFile("web/js/util.ts", List.of());

        assertThat(extractor.extract(List.of(a, js, ts), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:web/js/util.js");
    }

    @Test
    void literalFileTakesPrecedenceOverDirectoryIndex() {
        // ./mod matches both mod.js and mod/index.js; literal+ext wins (candidate order).
        Artifact a = jsFile("web/js/a.js", List.of(mod("./mod", 1, "es6")));
        Artifact file = jsFile("web/js/mod.js", List.of());
        Artifact index = jsFile("web/js/mod/index.js", List.of());

        assertThat(extractor.extract(List.of(a, file, index), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:web/js/mod.js");
    }

    @Test
    void twoSpecifiersResolvingToSameTargetEmitOneLink() {
        Artifact a = jsFile("web/js/a.js", List.of(mod("./b.js", 1, "es6"), mod("./b", 2, "require")));
        Artifact b = jsFile("web/js/b.js", List.of());

        assertThat(extractor.extract(List.of(a, b), d -> {})).hasSize(1);
    }

    @Test
    void rootLevelImporterResolvesSiblingModule() {
        // importer has no '/' in its path → dir is "" → "./b.js" resolves to "b.js"
        Artifact a = jsFile("a.js", List.of(mod("./b.js", 1, "es6")));
        Artifact b = jsFile("b.js", List.of());

        assertThat(extractor.extract(List.of(a, b), d -> {}))
                .extracting(Link::targetId).containsExactly("js.file:b.js");
    }

    @Test
    void tsxAndJsxRelativeImportsResolve() {
        Artifact a = jsFile("ui/a.tsx", List.of(mod("./Widget", 1, "es6"), mod("./Panel.jsx", 2, "es6")));
        Artifact widget = jsFile("ui/Widget.tsx", List.of());
        Artifact panel = jsFile("ui/Panel.jsx", List.of());

        assertThat(extractor.extract(List.of(a, widget, panel), d -> {}))
                .extracting(Link::targetId)
                .containsExactlyInAnyOrder("js.file:ui/Widget.tsx", "js.file:ui/Panel.jsx");
    }

    // ---- helpers ----

    private static Artifact jsFile(String loc, List<Map<String, Object>> moduleImports) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("moduleImports", moduleImports);
        String name = loc.substring(loc.lastIndexOf('/') + 1);
        return new Artifact("js.file:" + loc, "js.file", "root", name, loc, "s", loc, loc,
                fields, "javascript", "artifacts-1",
                List.of(new Evidence("javascript", loc, 1, 1, "", "e", Confidence.EXACT)));
    }

    private static Map<String, Object> mod(String specifier, int line, String syntax) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("specifier", specifier);
        m.put("line", line);
        m.put("syntax", syntax);
        return m;
    }
}
