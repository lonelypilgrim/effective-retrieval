package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.TestScopePredicate;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 466 (US1, FR-001, FR-003..FR-006, FR-008): the FreeMarker call site of the name-walk.
 * Rooted extraction runs first and is unchanged; walked templates outside the resolved roots are
 * appended in relative-path order, unless a valid {@code pluginSettings.freemarker.roots} is set.
 * The profile is hand-built with {@code resource.main: [modA/src/main/resources]}, so the
 * sourceRoots arm (and its {@code freemarker.defaults_displaced}) is the arm under test.
 */
class FreeMarkerNameWalkTest {

    private static final String ROOTED = "modA/src/main/resources/r.ftl";
    private static final String PAGE = "modA/template/x/Page.ftl";
    private static final String OTHER = "modB/template/Other.ftl";

    @TempDir
    Path projectRoot;

    private final FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();
    private final List<String> acceptCalls = new ArrayList<>();

    @Test
    void templateOutsideResolvedRootsIsWalked() throws IOException {
        baseFixture();

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(codes()).contains("freemarker.defaults_displaced");
        assertThat(ids(artifacts)).containsExactly(id(ROOTED), id(PAGE), id(OTHER));
    }

    @Test
    void walkedTemplateEqualsExplicitRootsExtraction() throws IOException {
        baseFixture();

        List<Artifact> walked = extract(profile(Map.of()), rel -> true);
        List<Artifact> explicit = extract(profile(roots(List.of("modA/template"))), rel -> true);

        assertThat(ids(walked)).contains(id(PAGE));
        assertThat(ids(explicit)).containsExactly(id(PAGE));
        assertThat(byId(walked, id(PAGE))).isEqualTo(byId(explicit, id(PAGE)));
    }

    @Test
    void rootedArtifactsAreUnchangedAndListedFirst() throws IOException {
        baseFixture();
        write("modA/src/main/resources/s.ftl", "<#macro s></#macro>");

        List<Artifact> walked = extract(profile(Map.of()), rel -> true);
        List<Artifact> rootedOnly = extract(profile(roots(List.of("modA/src/main/resources"))), rel -> true);

        assertThat(ids(rootedOnly)).containsExactly(id(ROOTED), id("modA/src/main/resources/s.ftl"));
        assertThat(walked).hasSizeGreaterThanOrEqualTo(rootedOnly.size());
        assertThat(walked.subList(0, rootedOnly.size())).isEqualTo(rootedOnly);
        assertThat(ids(walked.subList(rootedOnly.size(), walked.size()))).containsExactly(id(PAGE), id(OTHER));
    }

    @Test
    void walkedTemplatesAreAppendedInRelativePathOrder() throws IOException {
        for (String rel : List.of(ROOTED, "modB/z.ftl", "modA/template/b.ftl", "modA/template/a/c.ftl",
                "modA/template/a-b/c.ftl")) {
            write(rel, "${value}");
        }

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(artifacts).extracting(Artifact::sourceLocation).containsExactly(
                ROOTED, "modA/template/a-b/c.ftl", "modA/template/a/c.ftl", "modA/template/b.ftl", "modB/z.ftl");
    }

    @Test
    void templateUnderRootIsExtractedOnceAndAcceptedOnce() throws IOException {
        baseFixture();

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(codes()).contains("freemarker.defaults_displaced");
        assertThat(ids(artifacts)).filteredOn(id(ROOTED)::equals).hasSize(1);
        assertThat(acceptCalls).filteredOn(ROOTED::equals).hasSize(1);
    }

    @Test
    void validRootsOverrideSuppressesWalk() throws IOException {
        baseFixture();

        List<Artifact> artifacts = extract(profile(roots(List.of("modA/template"))), rel -> true);

        assertThat(codes()).doesNotContain("freemarker.malformed_settings");
        assertThat(ids(artifacts)).containsExactly(id(PAGE));
    }

    @Test
    void malformedRootsOverrideDoesNotSuppressWalk() throws IOException {
        baseFixture();

        List<Artifact> artifacts = extract(profile(Map.of("freemarker", Map.of("roots", "modA/template"))),
                rel -> true);

        assertThat(codes()).filteredOn("freemarker.malformed_settings"::equals).hasSize(1);
        assertThat(ids(artifacts)).containsExactly(id(ROOTED), id(PAGE), id(OTHER));
    }

    @Test
    void validOverrideWithOnlyMissingRootsStillSuppressesWalk() throws IOException {
        baseFixture();

        List<Artifact> artifacts = extract(profile(roots(List.of("nope"))), rel -> true);

        assertThat(artifacts).isEmpty();
        assertThat(sink).filteredOn(d -> d.code().equals("freemarker.no_roots_match"))
                .singleElement()
                .satisfies(d -> assertThat(d.details()).containsEntry("key", "pluginSettings.freemarker.roots"));
    }

    @Test
    void walkSkipsPrunedAndTestScopedTemplates() throws IOException {
        baseFixture();
        List<String> pruned = List.of("modA/target/x/T.ftl", "modA/node_modules/n.ftl");
        String testScoped = "modA/src/test/resources/t.ftl";
        for (String rel : pruned) {
            write(rel, "${pruned}");
            assertThat(TestScopePredicate.isTestSourceLocation(rel)).as(rel).isFalse();
        }
        write(testScoped, "${testScoped}");
        assertThat(PrunedDirectoryNames.isPruned("target")).isTrue();
        assertThat(PrunedDirectoryNames.isPruned("node_modules")).isTrue();
        assertThat(TestScopePredicate.isTestSourceLocation(testScoped)).isTrue();

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(ids(artifacts)).first().isEqualTo(id(ROOTED));
        assertThat(ids(artifacts.subList(1, artifacts.size()))).containsExactly(id(PAGE), id(OTHER));
    }

    @Test
    void walkHonoursFilePatternsSelector() throws IOException {
        baseFixture();
        write("modA/template/a.ftlh", "${ftlh}");
        write("modA/template/b.ftl", "${ftl}");

        List<Artifact> artifacts = extract(profile(Map.of("freemarker", Map.of("filePatterns", List.of("*.ftlh")))),
                rel -> true);

        assertThat(ids(artifacts)).containsExactly(id("modA/template/a.ftlh"));
    }

    @Test
    void walkHonoursLegacyExtensions() throws IOException {
        baseFixture();
        write("modA/template/x/Page.tmpl", "${tmpl}");

        List<Artifact> artifacts = extract(profile(Map.of("freemarker", Map.of("extensions", List.of(".tmpl")))),
                rel -> true);

        assertThat(ids(artifacts)).containsExactly(id("modA/template/x/Page.tmpl"));
    }

    @Test
    void zeroMatchCountsWalkAdmissionsBeforeAccept() throws IOException {
        write("modA/src/main/resources/notes.txt", "not a template");
        write("modB/template/Drop.ftl", "${drop}");

        List<Artifact> artifacts = extract(profile(Map.of("freemarker", Map.of("filePatterns", List.of("*.ftl")))),
                rel -> false);

        assertThat(acceptCalls).containsExactly("modB/template/Drop.ftl");
        assertThat(artifacts).isEmpty();
        assertThat(sink).noneMatch(d -> "pluginSettings.freemarker.filePatterns".equals(d.details().get("key")));
    }

    @Test
    void zeroMatchStillFiresWhenNothingMatchesAnywhere() throws IOException {
        write("modA/src/main/resources/notes.txt", "not a template");
        write("modB/template/readme.txt", "not a template");

        List<Artifact> artifacts = extract(profile(Map.of("freemarker", Map.of("filePatterns", List.of("*.ftl")))),
                rel -> true);

        assertThat(artifacts).isEmpty();
        assertThat(sink).filteredOn(d -> d.code().equals("freemarker.no_roots_match"))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.details()).containsEntry("key", "pluginSettings.freemarker.filePatterns");
                    assertThat(d.details()).containsEntry("configuredPatterns", List.of("*.ftl"));
                });
    }

    @Test
    void oversizedWalkedTemplateGetsFileTooLarge() throws IOException {
        baseFixture();
        Path big = projectRoot.resolve("modA/template/Big.ftl");
        try (RandomAccessFile file = new RandomAccessFile(big.toFile(), "rw")) {
            file.setLength(FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES + 1);
        }

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(sink).filteredOn(d -> d.code().equals("freemarker.file_too_large"))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.details()).containsOnlyKeys("path", "observedSize", "cap");
                    assertThat(d.details()).containsEntry("path", "modA/template/Big.ftl")
                            .containsEntry("observedSize", FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES + 1)
                            .containsEntry("cap", FreeMarkerTemplateExtractor.MAX_FILE_SIZE_BYTES);
                });
        assertThat(ids(artifacts)).containsExactly(id(ROOTED), id(PAGE), id(OTHER));
    }

    @Test
    void projectWithNothingToWalkEmitsNoNewDiagnostic() throws IOException {
        write(ROOTED, "${rooted}");

        List<Artifact> artifacts = extract(profile(Map.of()), rel -> true);

        assertThat(ids(artifacts)).containsExactly(id(ROOTED));
        assertThat(codes()).containsExactly("freemarker.defaults_displaced");
    }

    private void baseFixture() throws IOException {
        write(ROOTED, "<#macro r></#macro>");
        write(PAGE, "<#macro page>${shoppingCartProductStore}</#macro>");
        write(OTHER, "${otherTemplate}");
    }

    private List<Artifact> extract(ProjectProfile profile, Predicate<String> verdict) {
        sink.clear();
        acceptCalls.clear();
        return extractor.extract(projectRoot, profile, sink::add, rel -> {
            acceptCalls.add(rel);
            return verdict.test(rel);
        });
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("modA/src/main/resources")), null);
    }

    private static Map<String, Object> roots(List<String> roots) {
        return Map.of("freemarker", Map.of("roots", roots));
    }

    private List<String> codes() {
        return sink.stream().map(Diagnostic::code).toList();
    }

    private static String id(String relativePath) {
        return "ftl.template:" + relativePath;
    }

    private static List<String> ids(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::id).toList();
    }

    private static Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
