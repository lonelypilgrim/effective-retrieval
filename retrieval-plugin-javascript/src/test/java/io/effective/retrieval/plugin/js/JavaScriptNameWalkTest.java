package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.TestScopePredicate;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 466 (US2, FR-002, FR-003..FR-006, FR-008): the JavaScript call site of the name-walk. A
 * JS-family file outside the resolved roots is walked when a directory strictly below the project
 * root is named {@code webapp} or {@code static}, unless a valid {@code pluginSettings.javascript.roots}
 * is set.
 */
class JavaScriptNameWalkTest {

    private static final String APP = "web/src/main/webapp/js/app.js";
    private static final String SCRIPT = "function walked() { return 1; }\n";

    @TempDir
    Path tmp;

    private Path projectRoot;
    private final JavaScriptFileExtractor extractor = new JavaScriptFileExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();
    private final List<String> acceptCalls = new ArrayList<>();

    @BeforeEach
    void createProjectRoot() throws IOException {
        projectRoot = Files.createDirectories(tmp.resolve("proj"));
    }

    @Test
    void walkAncestorNamesAreClosed() {
        assertThat(JavaScriptFileExtractor.WALK_ANCESTOR_NAMES).isEqualTo(Set.of("webapp", "static"));
    }

    @Test
    void nestedWebModuleScriptIsWalked() throws IOException {
        Files.createDirectories(projectRoot.resolve("api/src/main/resources"));
        Files.createDirectories(projectRoot.resolve("web/src/main/resources"));
        write(projectRoot, APP, SCRIPT);
        ProjectProfile profile = profile(Map.of(), Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(),
                List.of("api/src/main/resources", "web/src/main/resources")));

        List<Artifact> artifacts = extract(projectRoot, profile, rel -> true);

        assertThat(codes()).contains("javascript.defaults_displaced");
        assertThat(ids(artifacts)).containsExactly(js(APP));
    }

    @Test
    void componentWebappScriptIsWalked() throws IOException {
        write(projectRoot, "comp/webapp/comp/js/util.js", SCRIPT);

        List<Artifact> artifacts = extract(projectRoot, null, rel -> true);

        assertThat(ids(artifacts)).containsExactly(js("comp/webapp/comp/js/util.js"));
    }

    @Test
    void walkHonoursFilePatternsSelector() throws IOException {
        write(projectRoot, "comp/webapp/js/a.es6", SCRIPT);
        write(projectRoot, "comp/webapp/js/b.js", SCRIPT);

        List<Artifact> artifacts = extract(projectRoot,
                profile(Map.of("javascript", Map.of("filePatterns", List.of("*.es6"))), Map.of()), rel -> true);

        // The walk uses the configured selector, not the default JS family: b.js is not walked.
        assertThat(ids(artifacts)).containsExactly(js("comp/webapp/js/a.es6"));
    }

    @Test
    void walkHonoursLegacyExtensions() throws IOException {
        write(projectRoot, "comp/webapp/js/a.es6", SCRIPT);
        write(projectRoot, "comp/webapp/js/b.js", SCRIPT);

        List<Artifact> artifacts = extract(projectRoot,
                profile(Map.of("javascript", Map.of("extensions", List.of(".es6"))), Map.of()), rel -> true);

        assertThat(ids(artifacts)).containsExactly(js("comp/webapp/js/a.es6"));
    }

    @Test
    void scriptsWithoutQualifyingAncestorOrInTestScopeAreNotWalked() throws IOException {
        List<String> noAncestor = List.of("tools/build/gulpfile.js", "docs/site/app.js");
        List<String> testScoped = List.of("src/test/resources/static/x.js", "web/src/test/webapp/spec.js",
                "src/integrationTest/static/y.js");
        for (String rel : noAncestor) {
            write(projectRoot, rel, SCRIPT);
            assertThat(TestScopePredicate.isTestSourceLocation(rel)).as(rel).isFalse();
        }
        for (String rel : testScoped) {
            write(projectRoot, rel, SCRIPT);
            assertThat(TestScopePredicate.isTestSourceLocation(rel)).as(rel).isTrue();
        }
        write(projectRoot, APP, SCRIPT);

        List<Artifact> artifacts = extract(projectRoot, null, rel -> true);

        assertThat(ids(artifacts)).containsExactly(js(APP));
    }

    @Test
    void ancestorsAboveTheProjectRootDoNotCount() throws IOException {
        Path rootNamedStatic = Files.createDirectories(tmp.resolve("static"));
        Path rootBelowStatic = Files.createDirectories(tmp.resolve("up/static/proj"));
        for (Path root : List.of(rootNamedStatic, rootBelowStatic)) {
            write(root, "lib/a.js", SCRIPT);
            write(root, "web/static/c.js", SCRIPT);
            assertThat(root.toAbsolutePath().normalize().toString().replace('\\', '/')).contains("/static");

            List<Artifact> artifacts = extract(root, null, rel -> true);

            assertThat(ids(artifacts)).as(root.toString()).containsExactly(js("web/static/c.js"));
        }
    }

    @Test
    void typeScriptFamilyIsWalked() throws IOException {
        for (String name : List.of("app.ts", "b.mjs", "c.cjs", "d.jsx", "e.tsx", "f.js", "g.css")) {
            write(projectRoot, "web/src/main/webapp/" + name, SCRIPT);
        }

        List<Artifact> artifacts = extract(projectRoot, null, rel -> true);

        assertThat(ids(artifacts)).containsExactly(js("web/src/main/webapp/app.ts"), js("web/src/main/webapp/b.mjs"),
                js("web/src/main/webapp/c.cjs"), js("web/src/main/webapp/d.jsx"), js("web/src/main/webapp/e.tsx"),
                js("web/src/main/webapp/f.js"));
    }

    @Test
    void testPackageBelowMainIsProduction() throws IOException {
        String rel = "web/src/main/webapp/js/test/x.js";
        write(projectRoot, rel, SCRIPT);
        assertThat(TestScopePredicate.isTestSourceLocation(rel)).isFalse();

        List<Artifact> artifacts = extract(projectRoot, null, rel2 -> true);

        assertThat(ids(artifacts)).containsExactly(js(rel));
    }

    @Test
    void walkedScriptEqualsExplicitRootsExtraction() throws IOException {
        Files.createDirectories(projectRoot.resolve("web/src/main/resources"));
        write(projectRoot, APP, "function app() { $.get(\"/api/items\"); }\nclass Cart { add(x) { return x; } }\n");
        Map<String, List<String>> sourceRoots =
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("web/src/main/resources"));

        List<Artifact> walked = extract(projectRoot, profile(Map.of(), sourceRoots), rel -> true);
        List<Artifact> explicit = extract(projectRoot,
                profile(Map.of("javascript", Map.of("roots", List.of("web/src/main/webapp"))), sourceRoots),
                rel -> true);

        assertThat(ids(walked)).contains(js(APP));
        assertThat(ids(explicit)).containsExactly(js(APP));
        assertThat(byId(walked, js(APP))).isEqualTo(byId(explicit, js(APP)));
    }

    @Test
    void overlappingRootsKeepTodaysExtractionAndWalkAddsNothingUnderThem() throws IOException {
        write(projectRoot, APP, SCRIPT);
        ProjectProfile profile = profile(Map.of(), Map.of(
                ProjectProfileRootKinds.WEB_RESOURCE.name(), List.of("web/src/main/webapp"),
                ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("web/src/main/webapp/js")));
        PluginRootResolver.ResolvedScope scope = PluginRootResolver.resolveScope(profile, "javascript",
                projectRoot, List.of("src/main/webapp"), null,
                ProjectProfileRootKinds.WEB_RESOURCE, ProjectProfileRootKinds.RESOURCE_MAIN);
        assertThat(scope.includedPaths()).containsExactlyInAnyOrder(
                projectRoot.resolve("web/src/main/webapp").toAbsolutePath().normalize(),
                projectRoot.resolve("web/src/main/webapp/js").toAbsolutePath().normalize());

        List<Artifact> artifacts = extract(projectRoot, profile, rel -> true);

        assertThat(codes()).contains("javascript.defaults_displaced");
        assertThat(ids(artifacts)).containsExactly(js(APP), js(APP));
    }

    @Test
    void validRootsOverrideSuppressesWalk() throws IOException {
        write(projectRoot, APP, SCRIPT);
        write(projectRoot, "comp/webapp/js/other.js", SCRIPT);
        ProjectProfile profile = profile(Map.of("javascript", Map.of("roots", List.of("web/src/main/webapp"))),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("web/src/main/resources")));

        List<Artifact> artifacts = extract(projectRoot, profile, rel -> true);

        assertThat(codes()).doesNotContain("javascript.malformed_settings");
        assertThat(ids(artifacts)).containsExactly(js(APP));
    }

    @Test
    void walkedScriptOverMaxFileSizeGetsFileTooLarge() throws IOException {
        String big = "comp/webapp/js/big.js";
        write(projectRoot, big, "function big() { return '" + "x".repeat(100) + "'; }\n");
        write(projectRoot, "comp/webapp/js/ok.js", "function ok() {}\n");
        long bigSize = Files.size(projectRoot.resolve(big));
        assertThat(bigSize).isGreaterThan(64L);

        List<Artifact> artifacts = extract(projectRoot,
                profile(Map.of("javascript", Map.of("maxFileSizeBytes", 64)), Map.of()), rel -> true);

        assertThat(sink).filteredOn(d -> d.code().equals("javascript.file_too_large"))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.details()).containsOnlyKeys("path", "observedSize", "cap");
                    assertThat(d.details()).containsEntry("path", big)
                            .containsEntry("observedSize", bigSize)
                            .containsEntry("cap", 64L);
                });
        assertThat(ids(artifacts)).containsExactly(js("comp/webapp/js/ok.js"));
    }

    @Test
    void zeroMatchCountsWalkAdmissionsBeforeAccept() throws IOException {
        write(projectRoot, "web/src/main/webapp/index.html", "<html></html>");
        write(projectRoot, "comp/webapp/js/drop.js", SCRIPT);
        ProjectProfile profile = profile(Map.of("javascript", Map.of("filePatterns", List.of("*.js"))),
                Map.of(ProjectProfileRootKinds.WEB_RESOURCE.name(), List.of("web/src/main/webapp")));

        List<Artifact> artifacts = extract(projectRoot, profile, rel -> false);

        assertThat(acceptCalls).containsExactly("comp/webapp/js/drop.js");
        assertThat(artifacts).isEmpty();
        assertThat(sink).noneMatch(d -> "pluginSettings.javascript.filePatterns".equals(d.details().get("key")));
    }

    @Test
    void escapingSymlinkIsSkippedWithoutDiagnostic() throws IOException {
        Path outside = write(Files.createDirectories(tmp.resolve("outside")), "evil.js", SCRIPT);
        write(projectRoot, "web/static/ok.js", SCRIPT);
        Path link = projectRoot.resolve("web/static/link.js");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException ex) {
            Assumptions.abort("symbolic links are not supported here: " + ex);
        }
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(link.toRealPath().startsWith(projectRoot.toRealPath())).isFalse();
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "test");
        ExtractionContext context = new ExtractionContext(profile, query -> {
            throw new AssertionError("Artifact lookup was not expected");
        });
        context.setPluginId("javascript");

        List<Artifact> artifacts = new JavaScriptRetrievalPlugin().artifactExtractors().get(0)
                .extract(projectRoot, context);

        assertThat(context.diagnostics()).isEmpty();
        assertThat(context.excludedFileCount()).isZero();
        assertThat(ids(artifacts)).containsExactly(js("web/static/ok.js"));
    }

    private List<Artifact> extract(Path root, ProjectProfile profile, Predicate<String> verdict) {
        sink.clear();
        acceptCalls.clear();
        return extractor.extract(root, profile, sink::add, rel -> {
            acceptCalls.add(rel);
            return verdict.test(rel);
        });
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                sourceRoots, null);
    }

    private List<String> codes() {
        return sink.stream().map(Diagnostic::code).toList();
    }

    private static String js(String relativePath) {
        return "js.file:" + relativePath;
    }

    private static List<String> ids(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::id).toList();
    }

    private static Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    private static Path write(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }
}
