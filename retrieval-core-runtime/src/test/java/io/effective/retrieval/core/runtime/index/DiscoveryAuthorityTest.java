package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscoveryAuthorityTest {
    @TempDir Path root;
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    private ProjectProfile resolve() {
        var input = loader.loadForIndex(root, diagnostics, "gen");
        var profile = input.profile();
        assertThat(input.loaded().pluginSettings()).isEqualTo(profile.pluginSettings());
        assertThat(input.loaded().excludePatterns()).isEqualTo(profile.excludePatterns());
        assertThat(input.loaded().includePatterns()).isEqualTo(profile.includePatterns());
        assertThat(input.loaded().manualLinks()).isEqualTo(profile.manualLinks());
        assertThat(input.loaded().sourceRoots()).isEqualTo(profile.sourceRoots());
        assertThat(profile.profileHash()).isEqualTo("gen");
        assertThat(profile.projectRoot()).isEqualTo(root);
        return new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root,profile).profile();
    }

    @Test
    void resolvedRootsCannotEraseTheDistinctionBetweenDetectionAndConsent() throws Exception {
        var resources = Files.createDirectories(root.resolve("src/main/resources"));
        Files.writeString(resources.resolve("input.txt"),"data");
        Files.writeString(root.resolve("pom.xml"),"<project><modelVersion>4.0.0</modelVersion>"
                + "<groupId>t</groupId><artifactId>a</artifactId><version>1</version></project>");
        var detected = resolve();
        assertThat(detected.profileAbsent()).isTrue();
        assertThat(detected.sourceRoots()).containsEntry("resource.main",List.of("src/main/resources"));
        for (String alias : List.of("resource.main","resources")) {
            Files.writeString(root.resolve("retrieval-profile.yml"),
                    "sourceRoots:\n  "+alias+": [src/main/resources]\n");
            var explicit = resolve();
            assertThat(explicit.sourceRoots()).isEqualTo(detected.sourceRoots());
            assertThat(explicit.profileAbsent()).isFalse();
        }
        Files.delete(root.resolve("retrieval-profile.yml"));
        assertThat(resolve().profileAbsent()).isTrue();
    }

    @Test
    void invalidEmptyUnrelatedAndMissingOverridesAllKeepThePriorScope() throws Exception {
        Path file = root.resolve("retrieval-profile.yml");
        assertThat(resolve().profileAbsent()).isTrue();
        for (String content : List.of("", "{}", "exclude: [unrelated]", "pluginSettings: {}",
                "sourceRoots: [", "sourceRoots: {resource.main: [nowhere]}",
                "sourceRoots: {resource.main: [../elsewhere]}", "sourceRoots: {resource.main: 123}")) {
            Files.writeString(file, content);
            assertThat(resolve().profileAbsent()).as(content).isFalse();
        }
        assertThat(diagnostics).anyMatch(d -> d.code().contains("malformed"));
        Files.delete(file);
        Files.createSymbolicLink(file,Path.of("dangling"));
        assertThat(resolve().profileAbsent()).isFalse();
        Files.delete(file);
        Files.createDirectory(file);
        assertThat(resolve().profileAbsent()).isFalse();
    }

    @Test
    void oldConstructorsConveyNoAssumptionAboutOperatorIntentOrRunState() {
        var old = new ProjectProfile("default",root,List.of(),List.of(),Map.of(),List.of(),Map.of(),"gen");
        assertThat(old.profileAbsent()).isFalse();
        assertThat(new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root,old)
                .profile().profileAbsent()).isFalse();
        var other = new ExtractionContext(old,null);
        assertThat(other.indexInputFingerprint()).isEmpty();
        var first = new ExtractionContext(old,null,"opaque-one");
        var second = new ExtractionContext(old,null,"opaque-two");
        assertThat(first.projectProfile()).isSameAs(old);
        assertThat(first.indexInputFingerprint()).isEqualTo("opaque-one");
        assertThat(second.indexInputFingerprint()).isEqualTo("opaque-two");
        assertThat(other.indexInputFingerprint()).isEmpty();
    }
}
