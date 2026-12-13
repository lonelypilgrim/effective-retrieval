package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JavaScriptFileExtractorTest {

    @TempDir
    Path projectRoot;

    private final JavaScriptFileExtractor extractor = new JavaScriptFileExtractor();

    @Test
    void simpleJsFileEmitsOneArtifactWithExpectedKindAndId() throws IOException {
        writeJs("src/main/webapp/js/app.js", "function init() { return 1; }\n");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).hasSize(1);
        Artifact a = artifacts.get(0);
        assertThat(a.kind()).isEqualTo("js.file");
        assertThat(a.id()).isEqualTo("js.file:src/main/webapp/js/app.js");
        assertThat(a.name()).isEqualTo("app.js");
        assertThat(a.producer()).isEqualTo("javascript");
        assertThat(sink).isEmpty();
    }

    @Test
    void functionDeclarationsAreExtractedWithLineNumbers() throws IOException {
        writeJs("src/main/webapp/js/util.js", """
                function alpha() {}

                function beta(x, y) {
                    return x + y;
                }

                function gamma() {}
                """);
        List<Diagnostic> sink = new ArrayList<>();

        Artifact a = extractor.extract(projectRoot, null, sink::add).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> functions = (List<Map<String, Object>>) a.fields().get("functions");
        assertThat(functions).hasSize(3);
        assertThat(functions).extracting(f -> f.get("name"))
                .containsExactly("alpha", "beta", "gamma");
        assertThat(functions.get(0)).containsEntry("line", 1);
        assertThat(functions.get(1)).containsEntry("line", 3);
        assertThat(functions.get(2)).containsEntry("line", 7);
    }

    @Test
    void ajaxUrlsExtractedFromJqueryAndFetchPatterns() throws IOException {
        writeJs("src/main/webapp/js/api.js", """
                $.ajax({url: "/api/users", method: "GET"});
                $.get("/api/orders");
                $.post("/api/save");
                fetch("/api/v2/items");
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> urls = (List<Map<String, Object>>) a.fields().get("ajaxUrls");
        assertThat(urls).extracting(u -> u.get("url"))
                .containsExactly("/api/users", "/api/orders", "/api/save", "/api/v2/items");
    }

    @Test
    void jquerySelectorsAndDataKeysExtracted() throws IOException {
        writeJs("src/main/webapp/js/ui.js", """
                $("#login-button").click(function() {});
                $(".alert-warning").hide();
                var el = $("#form");
                el.data("user-id");
                el.data("session-token");
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> selectors = (List<Map<String, Object>>) a.fields().get("jquerySelectors");
        assertThat(selectors).extracting(s -> s.get("selector"))
                .contains("#login-button", ".alert-warning", "#form");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dataKeys = (List<Map<String, Object>>) a.fields().get("dataKeys");
        assertThat(dataKeys).extracting(d -> d.get("key"))
                .containsExactly("user-id", "session-token");
    }

    @Test
    void es6ImportsExtracted() throws IOException {
        writeJs("src/main/webapp/js/mod.js", """
                import { foo } from "./foo.js";
                import bar from "../bar.js";
                import * as baz from "baz";
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> imports = (List<Map<String, Object>>) a.fields().get("es6Imports");
        assertThat(imports).extracting(i -> i.get("module"))
                .containsExactlyInAnyOrder("./foo.js", "../bar.js", "baz");
    }

    @Test
    void emptyFileEmitsEmptyFileDiagnosticAndNoArtifact() throws IOException {
        writeJs("src/main/webapp/js/empty.js", "");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("javascript.empty_file");
        assertThat(sink.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void fileExceedingMaxSizeIsSkippedWithDiagnostic() throws IOException {
        // Write a 600 KB file — exceeds the 512 KB default.
        StringBuilder big = new StringBuilder();
        while (big.length() < 600 * 1024) {
            big.append("function f").append(big.length()).append("() {}\n");
        }
        writeJs("src/main/webapp/js/big.js", big.toString());
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, null, sink::add);

        assertThat(artifacts).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.get(0).code()).isEqualTo("javascript.file_too_large");
        assertThat(sink.get(0).details()).containsKeys("path", "observedSize", "cap");
        assertThat(sink.get(0).details()).containsEntry("cap", 512L * 1024L);
    }

    @Test
    void operatorOverrideMaxFileSizeAcceptsLargerFile() throws IOException {
        StringBuilder big = new StringBuilder();
        while (big.length() < 600 * 1024) {
            big.append("function g").append(big.length()).append("() {}\n");
        }
        writeJs("src/main/webapp/js/bigger.js", big.toString());
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("maxFileSizeBytes", 1024 * 1024)));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1);
        assertThat(sink).isEmpty();
    }

    @Test
    void malformedMaxFileSizeEmitsDiagnosticAndUsesDefault() throws IOException {
        writeJs("src/main/webapp/js/x.js", "function ok() {}\n");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("maxFileSizeBytes", "not-a-number")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).hasSize(1); // default kicks in
        assertThat(sink).extracting(Diagnostic::code).contains("javascript.malformed_settings");
    }

    @Test
    void operatorConfiguredRootsAreUsed() throws IOException {
        writeJs("custom/js/path/widget.js", "function w() {}\n");
        ProjectProfile profile = profile(Map.of("javascript",
                Map.of("roots", List.of("custom/js/path"))));

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, d -> {});

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.get(0).sourceLocation()).isEqualTo("custom/js/path/widget.js");
    }

    @Test
    void sourceRootsAreUsedWhenNoPluginRootsConfigured() throws IOException {
        writeJs("custom/web/assets/source.js", "function sourceRoot() {}\n");
        writeJs("src/main/webapp/default.js", "function defaultRoot() {}\n");
        ProjectProfile profile = profile(Map.of(),
                Map.of(ProjectProfileRootKinds.WEB_RESOURCE.name(), List.of("custom/web")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // 466: the displaced default root is outside the resolved roots, so the name-walk admits it.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("js.file:custom/web/assets/source.js", "js.file:src/main/webapp/default.js");
        assertThat(artifacts.getFirst().sourceLocation())
                .isEqualTo("custom/web/assets/source.js");
        assertThat(artifacts.getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/web/assets/source.js");
        // The displaced default roots are reported, not silently skipped.
        assertThat(sink).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("javascript.defaults_displaced");
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
        });
    }

    @Test
    void sourceRootsOfIrrelevantKindsLeaveDefaultRootsActiveWithoutDisplacement() throws IOException {
        writeJs("src/main/webapp/default.js", "function defaultRoot() {}\n");
        // Only java roots are configured; the js plugin consults WEB_RESOURCE/RESOURCE_MAIN and must
        // keep its defaults without reporting displacement.
        ProjectProfile profile = profile(Map.of(),
                Map.of("java", List.of("custom/java")));
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("js.file:src/main/webapp/default.js");
        assertThat(sink).isEmpty();
    }

    @Test
    void evidenceCarriesLine1ToTotalLinesProducerJavascript() throws IOException {
        writeJs("src/main/webapp/js/short.js", "function a() {}\nfunction b() {}\nfunction c() {}\n");

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        assertThat(a.evidence()).hasSize(1);
        assertThat(a.evidence().get(0).producer()).isEqualTo("javascript");
        assertThat(a.evidence().get(0).sourcePath()).isEqualTo("src/main/webapp/js/short.js");
        assertThat(a.evidence().get(0).lineStart()).isEqualTo(1);
        assertThat(a.evidence().get(0).lineEnd()).isEqualTo(4);
    }

    @Test
    void sizeBytesFieldReflectsFileSize() throws IOException {
        String content = "function a() { return 'hello'; }\n";
        writeJs("src/main/webapp/js/measured.js", content);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        assertThat(a.fields()).containsEntry("sizeBytes",
                content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void multipleRootsAllScanned() throws IOException {
        writeJs("src/main/webapp/a.js", "function f1() {}\n");
        writeJs("src/main/static/b.js", "function f2() {}\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, null, d -> {});

        assertThat(artifacts).extracting(Artifact::name)
                .containsExactlyInAnyOrder("a.js", "b.js");
    }

    @Test
    void nonScriptExtensionsAreSkipped() throws IOException {
        // 057: .ts/.tsx/.jsx/.mjs/.cjs are now indexed by default; only non-script files are skipped.
        writeJs("src/main/webapp/js/style.css", "body { color: red; }\n");
        writeJs("src/main/webapp/js/notes.txt", "hello\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, null, d -> {});

        assertThat(artifacts).isEmpty();
    }

    // ---- 057 Foundational: JS/TS family default ----

    @Test
    void jsTsFamilyIndexedByDefault() throws IOException {
        writeJs("src/main/webapp/a.ts", "function f() {}\n");
        writeJs("src/main/webapp/b.tsx", "function g() {}\n");
        writeJs("src/main/webapp/c.jsx", "function h() {}\n");
        writeJs("src/main/webapp/d.mjs", "function i() {}\n");
        writeJs("src/main/webapp/e.cjs", "function j() {}\n");

        List<Artifact> arts = extractor.extract(projectRoot, null, d -> {});

        assertThat(arts).extracting(Artifact::name)
                .containsExactlyInAnyOrder("a.ts", "b.tsx", "c.jsx", "d.mjs", "e.cjs");
    }

    // ---- 057 US3 (C): modern symbol extraction ----

    @Test
    void functionFormsCarryKindDiscriminator() throws IOException {
        writeJs("src/main/webapp/js/s.js", """
                function init() {}
                const setup = () => {};
                var load = function() {};
                class Widget {
                    render() {}
                }
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        Map<String, String> kindByName = new HashMap<>();
        for (Map<String, Object> f : functions(a)) {
            kindByName.put((String) f.get("name"), (String) f.get("kind"));
        }
        assertThat(kindByName)
                .containsEntry("init", "declaration")
                .containsEntry("setup", "arrow")
                .containsEntry("load", "expression")
                .containsEntry("render", "method");
    }

    @Test
    void classesExtractedAndMethodEdgeCasesHandled() throws IOException {
        writeJs("src/main/webapp/js/c.js", """
                class Service {
                    constructor() {}
                    static create() {}
                    async load() {}
                    get name() { return this._n; }
                }
                const obj = {
                    shorthand() { return 1; }
                };
                if (cond) {
                }
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> classes = (List<Map<String, Object>>) a.fields().get("classes");
        assertThat(classes).extracting(c -> c.get("name")).containsExactly("Service");

        List<String> methodNames = new ArrayList<>();
        for (Map<String, Object> f : functions(a)) {
            if ("method".equals(f.get("kind"))) methodNames.add((String) f.get("name"));
        }
        assertThat(methodNames).contains("create", "load", "name");
        assertThat(methodNames).doesNotContain("constructor", "shorthand", "if");
    }

    @Test
    void languageDerivedFromExtension() throws IOException {
        writeJs("src/main/webapp/a.ts", "function f() {}\n");
        writeJs("src/main/webapp/b.tsx", "function g() {}\n");
        writeJs("src/main/webapp/c.jsx", "function h() {}\n");
        writeJs("src/main/webapp/d.js", "function i() {}\n");
        writeJs("src/main/webapp/e.mjs", "function j() {}\n");
        writeJs("src/main/webapp/f.cjs", "function k() {}\n");

        Map<String, String> langByName = new HashMap<>();
        for (Artifact a : extractor.extract(projectRoot, null, d -> {})) {
            langByName.put(a.name(), (String) a.fields().get("language"));
        }
        assertThat(langByName)
                .containsEntry("a.ts", "typescript")
                .containsEntry("b.tsx", "tsx")
                .containsEntry("c.jsx", "jsx")
                .containsEntry("d.js", "javascript")
                .containsEntry("e.mjs", "javascript")
                .containsEntry("f.cjs", "javascript");
    }

    @Test
    void functionsRetainNameAndLineForBackwardCompatibility() throws IOException {
        writeJs("src/main/webapp/app.js", "function init() {}\n");

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        Map<String, Object> first = functions(a).get(0);
        assertThat(first).containsEntry("name", "init").containsEntry("line", 1);
        assertThat(first).containsKey("kind"); // additive
    }

    // ---- 057 US4 (D): moduleImports capture ----

    @Test
    void moduleImportsCaptureEs6RequireAndDynamic() throws IOException {
        writeJs("src/main/webapp/js/m.js", """
                import { x } from "./a.js";
                const y = require("./b");
                const z = await import("./c.js");
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mods = (List<Map<String, Object>>) a.fields().get("moduleImports");
        Map<String, String> syntaxBySpec = new HashMap<>();
        for (Map<String, Object> m : mods) {
            syntaxBySpec.put((String) m.get("specifier"), (String) m.get("syntax"));
        }
        assertThat(syntaxBySpec)
                .containsEntry("./a.js", "es6")
                .containsEntry("./b", "require")
                .containsEntry("./c.js", "dynamic");
    }

    // ---- 057 US5: configurability ----

    @Test
    void extensionsOverrideRestrictsScanning() throws IOException {
        writeJs("src/main/webapp/a.js", "function f() {}\n");
        writeJs("src/main/webapp/b.ts", "function g() {}\n");
        ProjectProfile profile = profile(Map.of("javascript", Map.of("extensions", List.of(".js"))));

        List<Artifact> arts = extractor.extract(projectRoot, profile, d -> {});

        assertThat(arts).extracting(Artifact::name).containsExactly("a.js");
    }

    @Test
    void malformedExtensionsFallsBackToJsTsFamily() throws IOException {
        writeJs("src/main/webapp/a.ts", "function f() {}\n");
        ProjectProfile profile = profile(Map.of("javascript", Map.of("extensions", "not-a-list")));

        List<Artifact> arts = extractor.extract(projectRoot, profile, d -> {});

        assertThat(arts).extracting(Artifact::name).containsExactly("a.ts");
    }

    @Test
    void asyncAndSingleParamArrowFormsAreArrowKind() throws IOException {
        writeJs("src/main/webapp/js/arrows.js", """
                const fetchIt = async () => {};
                const square = x => x * x;
                let load = async (a, b) => a + b;
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        Map<String, String> kindByName = new HashMap<>();
        for (Map<String, Object> f : functions(a)) {
            kindByName.put((String) f.get("name"), (String) f.get("kind"));
        }
        assertThat(kindByName)
                .containsEntry("fetchIt", "arrow")
                .containsEntry("square", "arrow")
                .containsEntry("load", "arrow");
    }

    @Test
    void asyncFunctionExpressionIsExpressionKind() throws IOException {
        writeJs("src/main/webapp/js/expr.js", "const handler = async function() { return 1; };\n");

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        assertThat(functions(a)).anySatisfy(f -> assertThat(f)
                .containsEntry("name", "handler").containsEntry("kind", "expression"));
    }

    @Test
    void multipleClassesAreAllExtractedInLineOrder() throws IOException {
        writeJs("src/main/webapp/js/two.js", """
                class Alpha {}
                class Beta {}
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> classes = (List<Map<String, Object>>) a.fields().get("classes");
        assertThat(classes).extracting(c -> c.get("name")).containsExactly("Alpha", "Beta");
        assertThat(classes.get(0)).containsEntry("line", 1);
        assertThat(classes.get(1)).containsEntry("line", 2);
    }

    @Test
    void methodWithNestedParenthesesInArgsNotCaptured() throws IOException {
        // `[^()]*` arg matcher excludes calls/defaults containing parens — avoids false positives.
        writeJs("src/main/webapp/js/m.js", """
                class C {
                    ok() {}
                    skip(a = bar()) {}
                }
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        List<String> methods = new ArrayList<>();
        for (Map<String, Object> f : functions(a)) {
            if ("method".equals(f.get("kind"))) methods.add((String) f.get("name"));
        }
        assertThat(methods).contains("ok").doesNotContain("skip");
    }

    @Test
    void moduleImportsPreserveLineNumbersInOrder() throws IOException {
        writeJs("src/main/webapp/js/ord.js", """
                import a from "./a.js";
                import b from "./b.js";
                """);

        Artifact a = extractor.extract(projectRoot, null, d -> {}).get(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mods = (List<Map<String, Object>>) a.fields().get("moduleImports");
        assertThat(mods).extracting(m -> m.get("specifier")).containsExactly("./a.js", "./b.js");
        assertThat(mods.get(0)).containsEntry("line", 1);
        assertThat(mods.get(1)).containsEntry("line", 2);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> functions(Artifact a) {
        return (List<Map<String, Object>>) a.fields().get("functions");
    }

    private void writeJs(String relativePath, String content) throws IOException {
        Path p = projectRoot.resolve(relativePath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), sourceRoots, null);
    }
}
