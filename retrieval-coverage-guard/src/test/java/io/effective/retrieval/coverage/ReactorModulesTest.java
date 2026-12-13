package io.effective.retrieval.coverage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.coverage.ClassCoverageFloorRule.ReactorModule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reading the reactor's module list.
 *
 * <p>These cases cannot be reached through the real reactor, which is exactly one shape. That is
 * the point: the defect this class was extracted to fix — a module with no {@code <parent>} block
 * being silently dropped from the membership check — is invisible until a POM of that shape exists,
 * and by then the module would already be ungated behind a green build.
 */
class ReactorModulesTest {

    private static void writeModule(Path root, String directory, String pom, boolean mainSources)
            throws IOException {
        Path dir = Files.createDirectories(root.resolve(directory));
        Files.writeString(dir.resolve("pom.xml"), pom);
        if (mainSources) {
            Files.createDirectories(dir.resolve("src/main/java"));
        }
    }

    private static Path writeRoot(Path root, String... modules) throws IOException {
        StringBuilder pom = new StringBuilder("<project><artifactId>root</artifactId><modules>");
        for (String module : modules) {
            pom.append("<module>").append(module).append("</module>");
        }
        Path rootPom = root.resolve("pom.xml");
        Files.writeString(rootPom, pom.append("</modules></project>").toString());
        return rootPom;
    }

    private static String withParent(String artifactId, String extra) {
        return "<project><parent><groupId>g</groupId><artifactId>the-parent</artifactId>"
                + "</parent><artifactId>" + artifactId + "</artifactId>" + extra + "</project>";
    }

    @Test
    @DisplayName("a module's own artifactId is read, never its parent's")
    void ownArtifactIdNotParent(@TempDir Path root) throws IOException {
        writeModule(root, "mod-a", withParent("mod-a", ""), true);
        Path rootPom = writeRoot(root, "mod-a");

        assertThat(ReactorModules.of(rootPom))
                .containsExactly(new ReactorModule("mod-a", true, false));
    }

    @Test
    @DisplayName("a module with NO parent block is still read — the silent-drop defect")
    void parentlessModuleIsNotDropped(@TempDir Path root) throws IOException {
        // The first implementation took the SECOND <artifactId> in the file, reasoning that the
        // first belongs to <parent>. With no parent block there is no second match, so the module
        // was skipped entirely: never compared against the aggregate's groups, so a whole ungated
        // module could sit behind a green build. Caught by the final review, not by any run.
        writeModule(root, "standalone", "<project><artifactId>standalone</artifactId></project>", true);
        Path rootPom = writeRoot(root, "standalone");

        assertThat(ReactorModules.of(rootPom))
                .containsExactly(new ReactorModule("standalone", true, false));
    }

    @Test
    @DisplayName("a POM that lists <dependencies> before its own <artifactId> is still named correctly")
    void dependenciesBeforeArtifactIdDoNotStealTheName(@TempDir Path root) throws IOException {
        // Maven's model is order-insensitive. Named after its first dependency, this module would
        // be looked up in the aggregate under `retrieval-core-api` — which IS a group — so the
        // lookup succeeds and the real module is never membership-checked. Same silent-drop class
        // as the parentless case, one step further out.
        writeModule(
                root,
                "unusual",
                "<project><parent><artifactId>the-parent</artifactId></parent>"
                        + "<dependencies><dependency><groupId>io.effective.retrieval</groupId>"
                        + "<artifactId>retrieval-core-api</artifactId></dependency></dependencies>"
                        + "<artifactId>unusual</artifactId></project>",
                true);
        Path rootPom = writeRoot(root, "unusual");

        assertThat(ReactorModules.of(rootPom))
                .containsExactly(new ReactorModule("unusual", true, false));
    }

    @Test
    @DisplayName("an <artifactId> inside a comment does not become the module's name")
    void commentedArtifactIdIsIgnored(@TempDir Path root) throws IOException {
        writeModule(
                root,
                "real",
                "<project><!-- <artifactId>ghost</artifactId> -->"
                        + "<artifactId>real</artifactId></project>",
                true);
        Path rootPom = writeRoot(root, "real");

        assertThat(ReactorModules.of(rootPom))
                .containsExactly(new ReactorModule("real", true, false));
    }

    @Test
    @DisplayName("a COMMENTED-OUT jacoco.skip does not opt a module out — the third silent-drop shape")
    void commentedJacocoSkipIsNotAnOptOut(@TempDir Path root) throws IOException {
        // Commenting the skip out is the natural way to RE-ENABLE coverage on a module. Read from
        // raw text it looked like an active opt-out, which drops the module from the gated set and
        // leaves its classes ungated behind a green build — the same family as the parentless and
        // dependencies-first shapes, and the likeliest of the three.
        writeModule(
                root,
                "re-enabled",
                withParent("re-enabled", "<properties><!-- <jacoco.skip>true</jacoco.skip> --></properties>"),
                true);
        Path rootPom = writeRoot(root, "re-enabled");

        assertThat(ReactorModules.of(rootPom))
                .containsExactly(new ReactorModule("re-enabled", true, false));
    }

    @Test
    @DisplayName("a module with no artifactId at all is an error, never a quiet omission")
    void unnameableModuleFailsLoudly(@TempDir Path root) throws IOException {
        writeModule(root, "nameless", "<project><parent><artifactId>p</artifactId></parent></project>", true);
        Path rootPom = writeRoot(root, "nameless");

        assertThatThrownBy(() -> ReactorModules.of(rootPom))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ClassCoverageFloorRule.CANNOT_MEASURE)
                .hasMessageContaining("cannot name");
    }

    @Test
    @DisplayName("a declared module whose POM is missing is an error, not a shorter list")
    void missingModulePomFailsLoudly(@TempDir Path root) throws IOException {
        Path rootPom = writeRoot(root, "ghost");

        assertThatThrownBy(() -> ReactorModules.of(rootPom))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ClassCoverageFloorRule.CANNOT_MEASURE);
    }

    @Test
    @DisplayName("main sources and the jacoco.skip carve-out are both detected")
    void gatingFlagsAreRead(@TempDir Path root) throws IOException {
        writeModule(root, "with-main", withParent("with-main", ""), true);
        writeModule(root, "tests-only", withParent("tests-only", ""), false);
        writeModule(
                root,
                "opted-out",
                withParent("opted-out", "<properties><jacoco.skip>true</jacoco.skip></properties>"),
                true);
        // Whitespace inside the element must not smuggle a module back into the gated set.
        writeModule(
                root,
                "opted-out-spaced",
                withParent("opted-out-spaced", "<properties><jacoco.skip>  true  </jacoco.skip></properties>"),
                true);
        Path rootPom = writeRoot(root, "with-main", "tests-only", "opted-out", "opted-out-spaced");

        List<ReactorModule> modules = ReactorModules.of(rootPom);

        assertThat(modules)
                .containsExactly(
                        new ReactorModule("with-main", true, false),
                        new ReactorModule("tests-only", false, false),
                        new ReactorModule("opted-out", true, true),
                        new ReactorModule("opted-out-spaced", true, true));
        assertThat(modules.stream().filter(ReactorModule::gated).map(ReactorModule::artifactId))
                .as("only the module with main sources and no opt-out is gated")
                .containsExactly("with-main");
    }

    @Test
    @DisplayName("the real reactor reads cleanly and every gated module is named")
    void theRealReactorParses() {
        // Cheap regression on the thing the fixtures cannot cover: that the real POMs still match
        // the shapes assumed above.
        List<ReactorModule> modules = ReactorModules.of(Path.of("..", "pom.xml"));

        assertThat(modules).hasSizeGreaterThan(35);
        assertThat(modules).allSatisfy(module ->
                assertThat(module.artifactId()).isNotBlank().doesNotContain("<"));
        assertThat(modules.stream().filter(ReactorModule::gated).map(ReactorModule::artifactId))
                .contains("retrieval-core-api", "retrieval-core-runtime", "retrieval-mcp")
                .as("the two deliberate jacoco.skip carve-outs are NOT gated")
                .doesNotContain("retrieval-distribution", "sample-enterprise-app");
    }
}
