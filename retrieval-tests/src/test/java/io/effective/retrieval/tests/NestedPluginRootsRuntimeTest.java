package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScopePredicate;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.plugin.freemarker.FreeMarkerRetrievalPlugin;
import io.effective.retrieval.plugin.js.JavaScriptRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 466: the name-walk through the real pipeline. Each fixture is indexed by
 * {@link IncrementalOracleHarness#index} with exactly the FreeMarker and JavaScript plugins, so the
 * real Maven layout detector publishes the module roots and the coordinator's counters are isolated
 * to these two plugins.
 */
class NestedPluginRootsRuntimeTest {

    private static final String ROOTED_FTL = "modA/src/main/resources/r.ftl";
    private static final String PAGE = "modA/template/x/Page.ftl";
    private static final String OTHER = "modB/template/Other.ftl";
    private static final String APP = "web/src/main/webapp/js/app.js";

    @TempDir
    Path work;

    // ---------------------------------------------------------------- US1 (FreeMarker)

    @Test
    void componentTemplateInMavenModuleIsIndexed() throws IOException {
        Path root = mavenTwoModuleFixture("proj");

        IndexingManifest manifest = index(root);

        assertThat(pluginCodes(manifest, "freemarker")).contains("freemarker.defaults_displaced");
        assertThat(ftlIds(IncrementalOracleHarness.capture(root)))
                .containsExactly(ftl(ROOTED_FTL), ftl(PAGE), ftl(OTHER));
    }

    @Test
    void testScopedTemplateInModuleIsNotIndexed() throws IOException {
        Path root = mavenTwoModuleFixture("proj");
        String fixture = "modA/src/test/resources/fixture.ftl";
        write(root, fixture, "${testFixture}");
        assertThat(TestScopePredicate.isTestSourceLocation(fixture)).isTrue();

        IndexingManifest manifest = index(root);

        assertThat(pluginCodes(manifest, "freemarker")).contains("freemarker.defaults_displaced");
        for (String kind : List.of("ftl.source", "resource.main", "web.resource")) {
            assertThat(manifest.profileRoots().getOrDefault(kind, List.of()))
                    .as("no FreeMarker root contains the fixture (%s)", kind)
                    .noneMatch(r -> fixture.startsWith(r + "/"));
        }
        assertThat(ftlIds(IncrementalOracleHarness.capture(root)))
                .containsExactly(ftl(ROOTED_FTL), ftl(PAGE), ftl(OTHER));
    }

    @Test
    void overlapCountsEachExcludedFileOnce() throws IOException {
        Path root = mavenTwoModuleFixture("proj");
        String rootedDrop = "modA/src/main/resources/drop1.ftl";
        String walkedDrop = "modA/template/drop2.ftl";
        write(root, rootedDrop, "${drop1}");
        write(root, walkedDrop, "${drop2}");
        write(root, "retrieval-profile.yml", "exclude:\n  - \"**/drop*.ftl\"\n");
        FileSelector selector = FileSelector.of(List.of(), List.of("**/drop*.ftl"));
        assertThat(selector.accepts(rootedDrop)).isFalse();
        assertThat(selector.accepts(walkedDrop)).isFalse();

        IndexingManifest manifest = index(root);

        assertThat(pluginCodes(manifest, "freemarker")).contains("freemarker.defaults_displaced");
        assertThat(manifest.diagnostics())
                .filteredOn(d -> d.code().equals(ProfileDiagnosticCodes.FILES_EXCLUDED))
                .singleElement()
                .satisfies(d -> assertThat(((Number) d.details().get("excludedFileCount")).longValue())
                        .isEqualTo(2L));
    }

    @Test
    void walkedArtifactsAndLinksEqualExplicitRootsRun() throws IOException {
        Path walked = mavenTwoModuleFixture("walked");
        write(walked, PAGE, "<#macro page>${shoppingCartProductStore}</#macro>\n<script src=\"/js/rooted.js\"></script>\n");
        write(walked, "modA/src/main/resources/js/rooted.js", "function rooted() { return 1; }\n");
        write(walked, APP, "import { util } from \"./util.js\";\nfunction app() { return util(); }\n");
        write(walked, "web/src/main/webapp/js/util.js", "export function util() { return 2; }\n");
        Path explicitFtl = copyOf(walked, "explicit-ftl");
        write(explicitFtl, "retrieval-profile.yml",
                "pluginSettings:\n  freemarker:\n    roots:\n      - \"modA/template\"\n");
        Path explicitJs = copyOf(walked, "explicit-js");
        write(explicitJs, "retrieval-profile.yml",
                "pluginSettings:\n  javascript:\n    roots:\n      - \"web/src/main/webapp\"\n");

        index(walked);
        index(explicitFtl);
        index(explicitJs);
        IndexCapture walkedCapture = IncrementalOracleHarness.capture(walked);

        // FreeMarker half: the walked template against a pluginSettings.freemarker.roots run.
        assertThat(walkedCapture.artifactsById()).containsKey(ftl(PAGE));
        Map<String, Object> walkedPage = touching(walkedCapture, PAGE, ftl(PAGE));
        assertThat(linkKeys(walkedPage))
                .containsExactly(ftl(PAGE) + "|template.loads_js|js.file:modA/src/main/resources/js/rooted.js");
        assertThat(walkedPage).isEqualTo(touching(IncrementalOracleHarness.capture(explicitFtl), PAGE, ftl(PAGE)));

        // JavaScript half: the walked script against a pluginSettings.javascript.roots run.
        assertThat(walkedCapture.artifactsById()).containsKey(js(APP));
        Map<String, Object> walkedApp = touching(walkedCapture, APP, js(APP));
        assertThat(linkKeys(walkedApp)).containsExactly(js(APP) + "|js.imports|" + js("web/src/main/webapp/js/util.js"));
        assertThat(walkedApp).isEqualTo(touching(IncrementalOracleHarness.capture(explicitJs), APP, js(APP)));
    }

    @Test
    void addedWalkedFileFallsBackAndIsIndexed() throws IOException {
        Path root = mavenTwoModuleFixture("proj");
        index(root);
        write(root, "modA/template/x/New.ftl", "${newTemplate}");

        IndexingManifest second = index(root);

        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(fallbackReason(second)).isEqualTo("unsupported_edit_class");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKey(ftl("modA/template/x/New.ftl"));
        assertEqualsFreshFullIndex(root, after);
    }

    @Test
    void deletedWalkedFileFallsBackAndIsRemoved() throws IOException {
        Path root = mavenTwoModuleFixture("proj");
        index(root);
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKey(ftl(PAGE));
        Files.delete(root.resolve(PAGE));

        IndexingManifest second = index(root);

        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(fallbackReason(second)).isEqualTo("unsupported_edit_class");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).doesNotContainKey(ftl(PAGE)).containsKey(ftl(OTHER));
        assertEqualsFreshFullIndex(root, after);
    }

    @Test
    void modifiedWalkedFileReindexesIncrementally() throws IOException {
        Path root = mavenTwoModuleFixture("proj");
        index(root);
        assertThat(IncrementalOracleHarness.capture(root).artifactsById()).containsKey(ftl(PAGE));
        write(root, PAGE, "<#macro page>${shoppingCartRenamed}</#macro>");

        IndexingManifest second = index(root);

        assertThat(IncrementalOracleHarness.runType(second)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        var served = IncrementalOracleHarness.captureServed(root);
        assertThat(served.get(ftl(PAGE))).isNotNull();
        assertThat(served.get(ftl(PAGE)).searchableText())
                .contains("shoppingCartRenamed")
                .doesNotContain("shoppingCartProductStore");
        IndexCapture after = IncrementalOracleHarness.capture(root);
        assertThat(after.artifactsById()).containsKey(ftl(OTHER));
        assertEqualsFreshFullIndex(root, after);
    }

    // ---------------------------------------------------------------- US2 (JavaScript)

    @Test
    void nestedWebModuleScriptIsIndexed() throws IOException {
        Path root = Files.createDirectories(work.resolve("proj"));
        write(root, "pom.xml", aggregatorPom("api", "web"));
        write(root, "api/pom.xml", modulePom("api"));
        write(root, "web/pom.xml", modulePom("web"));
        Files.createDirectories(root.resolve("api/src/main/resources"));
        Files.createDirectories(root.resolve("web/src/main/resources"));
        write(root, APP, "function app() { return 1; }\n");

        IndexingManifest manifest = index(root);

        assertThat(manifest.profileRoots().get("resource.main"))
                .containsExactlyInAnyOrder("api/src/main/resources", "web/src/main/resources");
        assertThat(pluginCodes(manifest, "javascript")).contains("javascript.defaults_displaced");
        assertThat(jsIds(IncrementalOracleHarness.capture(root))).containsExactly(js(APP));
    }

    @Test
    void componentWebappScriptIsIndexed() throws IOException {
        Path root = Files.createDirectories(work.resolve("proj"));
        write(root, "comp/webapp/comp/js/util.js", "function util() { return 1; }\n");
        write(root, "comp/script/build.js", "function build() { return 1; }\n");

        index(root);

        assertThat(jsIds(IncrementalOracleHarness.capture(root))).containsExactly(js("comp/webapp/comp/js/util.js"));
    }

    @Test
    void walkedTemplateLoadsWalkedScript() throws IOException {
        Path root = Files.createDirectories(work.resolve("proj"));
        write(root, "comp/template/page.ftl", "<#macro page></#macro>\n<script src=\"/comp/js/util.js\"></script>\n");
        write(root, "comp/webapp/comp/js/util.js", "function util() { return 1; }\n");

        index(root);
        IndexCapture capture = IncrementalOracleHarness.capture(root);

        assertThat(capture.artifactsById()).containsKey(ftl("comp/template/page.ftl"));
        assertThat(capture.linksByKey().values())
                .filteredOn(l -> l.type().equals("template.loads_js"))
                .extracting(l -> l.sourceId() + " -> " + l.targetId())
                .containsExactly(ftl("comp/template/page.ftl") + " -> " + js("comp/webapp/comp/js/util.js"));
    }

    // ---------------------------------------------------------------- US3 (unchanged behaviour)

    @Test
    void singleModuleWebappAddsExactlyItsScript() throws IOException {
        Path walked = Files.createDirectories(work.resolve("walked"));
        write(walked, "pom.xml", modulePom("single"));
        write(walked, "src/main/resources/t.ftl", "<#macro t>${single}</#macro>");
        write(walked, "src/main/webapp/js/a.js", "function a() { return 1; }\n");
        Path override = copyOf(walked, "override");
        write(override, "retrieval-profile.yml",
                "pluginSettings:\n  javascript:\n    roots:\n      - \"src/main/resources\"\n");

        IndexingManifest manifest = index(walked);
        index(override);
        IndexCapture walkedCapture = IncrementalOracleHarness.capture(walked);
        IndexCapture overrideCapture = IncrementalOracleHarness.capture(override);

        assertThat(pluginCodes(manifest, "javascript")).contains("javascript.defaults_displaced");
        assertThat(walkedCapture.artifactsById()).containsKey(ftl("src/main/resources/t.ftl"));
        java.util.Set<String> added = new java.util.TreeSet<>(walkedCapture.artifactsById().keySet());
        added.removeAll(overrideCapture.artifactsById().keySet());
        assertThat(added).containsExactly(js("src/main/webapp/js/a.js"));
        assertThat(walkedCapture.artifactsById().get(ftl("src/main/resources/t.ftl")))
                .isEqualTo(overrideCapture.artifactsById().get(ftl("src/main/resources/t.ftl")));
    }

    @Test
    void projectRootAsSourceRootMakesWalkAddNothing() throws IOException {
        Path root = Files.createDirectories(work.resolve("proj"));
        write(root, "retrieval-profile.yml",
                "sourceRoots:\n  resource.main: [ \".\" ]\nexclude:\n  - \"**/drop*.ftl\"\n");
        write(root, "a/drop1.ftl", "${drop1}");
        write(root, "a/keep.ftl", "${keep}");
        write(root, "web/static/app.js", "function app() { return 1; }\n");

        IndexingManifest manifest = index(root);

        assertThat(manifest.profileRoots().get("resource.main")).containsExactly(".");
        assertThat(IncrementalOracleHarness.capture(root).artifactsById().keySet())
                .containsExactly(ftl("a/keep.ftl"), js("web/static/app.js"));
        assertThat(manifest.diagnostics())
                .filteredOn(d -> d.code().equals(ProfileDiagnosticCodes.FILES_EXCLUDED))
                .singleElement()
                .satisfies(d -> assertThat(((Number) d.details().get("excludedFileCount")).longValue())
                        .isEqualTo(1L));
    }

    // ---------------------------------------------------------------- fixtures and helpers

    /**
     * Root aggregator pom with modules {@code modA} and {@code modB}; {@code modA/src/main/resources}
     * exists, so the Maven detector publishes it as {@code resource.main} and FreeMarker's defaults
     * are displaced. The two templates outside it are reachable only by the walk.
     */
    private Path mavenTwoModuleFixture(String name) throws IOException {
        Path root = Files.createDirectories(work.resolve(name));
        write(root, "pom.xml", aggregatorPom("modA", "modB"));
        write(root, "modA/pom.xml", modulePom("modA"));
        write(root, "modB/pom.xml", modulePom("modB"));
        write(root, ROOTED_FTL, "<#macro r></#macro>");
        write(root, PAGE, "<#macro page>${shoppingCartProductStore}</#macro>");
        write(root, OTHER, "${otherTemplate}");
        return root;
    }

    static String aggregatorPom(String... modules) {
        String moduleXml = java.util.Arrays.stream(modules)
                .map(m -> "    <module>" + m + "</module>\n")
                .collect(Collectors.joining());
        return "<project>\n  <modelVersion>4.0.0</modelVersion>\n  <groupId>g</groupId>\n"
                + "  <artifactId>root</artifactId>\n  <version>1</version>\n  <packaging>pom</packaging>\n"
                + "  <modules>\n" + moduleXml + "  </modules>\n</project>\n";
    }

    static String modulePom(String artifactId) {
        return "<project>\n  <modelVersion>4.0.0</modelVersion>\n  <groupId>g</groupId>\n"
                + "  <artifactId>" + artifactId + "</artifactId>\n  <version>1</version>\n</project>\n";
    }

    static List<RetrievalPlugin> plugins() {
        return List.of(new FreeMarkerRetrievalPlugin(), new JavaScriptRetrievalPlugin());
    }

    static IndexingManifest index(Path root) {
        return IncrementalOracleHarness.index(root, plugins());
    }

    static List<String> pluginCodes(IndexingManifest manifest, String pluginId) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals(pluginId))
                .flatMap(s -> s.diagnostics().stream())
                .map(Diagnostic::code)
                .toList();
    }

    static String fallbackReason(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK))
                .findFirst()
                .map(d -> String.valueOf(d.details().get("reason")))
                .orElse("<no fallback diagnostic>");
    }

    static String ftl(String relativePath) {
        return "ftl.template:" + relativePath;
    }

    static String js(String relativePath) {
        return "js.file:" + relativePath;
    }

    static List<String> ftlIds(IndexCapture capture) {
        return idsOfKind(capture, "ftl.template");
    }

    static List<String> jsIds(IndexCapture capture) {
        return idsOfKind(capture, "js.file");
    }

    private static List<String> idsOfKind(IndexCapture capture, String kind) {
        return capture.artifactsById().values().stream()
                .filter(a -> a.kind().equals(kind))
                .map(IncrementalOracleHarness.ArtifactView::id)
                .toList();
    }

    /** The artifacts and links whose location, evidence path or endpoint is {@code relativePath}. */
    static Map<String, Object> touching(IndexCapture capture, String relativePath, String artifactId) {
        Map<String, Object> out = new TreeMap<>();
        capture.artifactsById().forEach((id, view) -> {
            if (relativePath.equals(view.sourceLocation()) || evidenceTouches(view.evidence(), relativePath)) {
                out.put("artifact " + id, view);
            }
        });
        capture.linksByKey().forEach((key, view) -> {
            if (artifactId.equals(view.sourceId()) || artifactId.equals(view.targetId())
                    || evidenceTouches(view.evidence(), relativePath)) {
                out.put("link " + key, view);
            }
        });
        return out;
    }

    static List<String> linkKeys(Map<String, Object> touching) {
        return touching.keySet().stream()
                .filter(k -> k.startsWith("link "))
                .map(k -> k.substring("link ".length()))
                .toList();
    }

    private static boolean evidenceTouches(List<String> evidence, String relativePath) {
        return evidence.stream().anyMatch(e -> e.split("\\|", -1)[1].equals(relativePath));
    }

    Path copyOf(Path source, String name) throws IOException {
        Path target = Files.createDirectories(work.resolve(name));
        IncrementalOracleHarness.copyTreeExcludingWorkspace(source, target);
        return target;
    }

    void assertEqualsFreshFullIndex(Path root, IndexCapture actual) throws IOException {
        Path fresh = copyOf(root, root.getFileName() + "-fresh");
        index(fresh);
        IndexCapture expected = IncrementalOracleHarness.capture(fresh);
        assertThat(actual.artifactsById()).isEqualTo(expected.artifactsById());
        assertThat(actual.linksByKey()).isEqualTo(expected.linksByKey());
    }

    static void write(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
