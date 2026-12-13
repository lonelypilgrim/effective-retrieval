package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 — which files the plugin reads.
 *
 * <p>This is the class that makes the artifact extractors {@code PER_FILE_SAFE}: every candidate goes
 * through {@link ExtractionContext#accepts(String)}, so an excluded file produces no artifacts and an
 * unchanged file's cached artifacts are provably identical to re-extracting it. It had no direct test
 * until the 2:1 executable-test floor said the module was short — and a file-selection bug here is
 * invisible in every other test, because they all construct the extractors on a tree that is entirely
 * accepted.
 */
class JaxrsSourceFilesTest {

    @TempDir
    Path projectRoot;

    private ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    private ExtractionContext context(java.util.function.Predicate<String> accepted) {
        return new ExtractionContext(profile(), query -> null) {
            @Override
            public boolean accepts(String relativePath) {
                return accepted.test(relativePath);
            }
        };
    }

    private Path write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private List<String> resolved(java.util.function.Predicate<String> accepted) {
        return JaxrsSourceFiles.resolve(projectRoot, context(accepted)).stream()
                .map(p -> JaxrsSourceFiles.relativize(projectRoot, p)).toList();
    }

    @Test
    @DisplayName("Java files under src/main/java are resolved")
    void javaFilesUnderSrcMainJavaAreResolved() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme; class A {}");
        write("src/main/java/com/acme/B.java", "package com.acme; class B {}");

        assertThat(resolved(p -> true))
                .containsExactlyInAnyOrder("src/main/java/com/acme/A.java",
                        "src/main/java/com/acme/B.java");
    }

    @Test
    @DisplayName("a NON-Java file is never resolved")
    void aNonJavaFileIsNeverResolved() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme; class A {}");
        write("src/main/java/com/acme/notes.txt", "not java");
        write("src/main/java/com/acme/config.xml", "<x/>");

        assertThat(resolved(p -> true)).containsExactly("src/main/java/com/acme/A.java");
    }

    @Test
    @DisplayName("anything under a target/ directory is excluded — generated output is not source")
    void anythingUnderTargetIsExcluded() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme; class A {}");
        write("src/main/java/target/Generated.java", "class Generated {}");

        assertThat(resolved(p -> true)).containsExactly("src/main/java/com/acme/A.java");
    }

    @Test
    @DisplayName("FR-021 — a file the context REJECTS is not resolved, which is what earns PER_FILE_SAFE")
    void aRejectedFileIsNotResolved() throws IOException {
        write("src/main/java/com/acme/Kept.java", "package com.acme; class Kept {}");
        write("src/main/java/com/acme/Dropped.java", "package com.acme; class Dropped {}");

        // The incremental fast path expresses "this file is unchanged, use its cache" by rejecting it
        // here. If the walk ignored accepts(), the plugin would re-extract unchanged files and its
        // PER_FILE_SAFE declaration would be a claim it does not honour.
        assertThat(resolved(p -> !p.endsWith("Dropped.java")))
                .containsExactly("src/main/java/com/acme/Kept.java");
        assertThat(resolved(p -> false)).isEmpty();
    }

    @Test
    @DisplayName("a project with no src/main/java resolves nothing rather than throwing")
    void aProjectWithNoSourceRootResolvesNothing() {
        assertThat(resolved(p -> true)).isEmpty();
    }

    @Test
    @DisplayName("the result is deterministically sorted, so artifact order is stable across runs")
    void theResultIsDeterministicallySorted() throws IOException {
        write("src/main/java/com/acme/Zebra.java", "package com.acme; class Zebra {}");
        write("src/main/java/com/acme/Apple.java", "package com.acme; class Apple {}");
        write("src/main/java/com/acme/Mango.java", "package com.acme; class Mango {}");

        // An unsorted walk makes ids stable but ORDER unstable, which turns every golden comparison
        // and every byte-identity check into a coin flip.
        assertThat(resolved(p -> true)).isSorted();
    }

    @Test
    @DisplayName("relativize produces a project-root-relative path with forward slashes")
    void relativizeProducesAProjectRootRelativePath() throws IOException {
        Path file = write("src/main/java/com/acme/A.java", "package com.acme; class A {}");

        // Evidence paths must be project-root-relative (Principle III). An absolute path here would
        // leak the developer's home directory into every artifact in the index.
        String relative = JaxrsSourceFiles.relativize(projectRoot, file);
        assertThat(relative).isEqualTo("src/main/java/com/acme/A.java");
        assertThat(relative).doesNotContain("\\").doesNotStartWith("/");
    }

    @Test
    @DisplayName("relativize leaves a path OUTSIDE the project root alone rather than inventing one")
    void relativizeLeavesAnOutsidePathAlone() {
        Path outside = Path.of("/somewhere/else/Other.java");

        // ..-climbing out of the project would produce a nonsense evidence path; returning the path
        // as written keeps the anomaly visible instead of disguising it.
        assertThat(JaxrsSourceFiles.relativize(projectRoot, outside))
                .isEqualTo("/somewhere/else/Other.java");
    }

    @Test
    @DisplayName("FR-025c — a file reachable from two OVERLAPPING roots is resolved twice by the walk")
    void aFileReachableFromTwoOverlappingRootsIsResolvedTwiceByTheWalk() throws IOException {
        write("src/main/java/com/acme/A.java", "package com.acme; class A {}");
        ProjectProfile overlapping = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java"),
                        "tests", List.of("src/main")), "gen-1");

        // The resolver returns both roots and `src/main` contains `src/main/java`, so the walk yields
        // the same file twice. That is the WALK's contract, deliberately pinned: the extractors
        // de-duplicate on top of it (FR-025c), and this test is what makes that de-duplication
        // falsifiable — without it, removing the de-dup breaks nothing anywhere.
        List<String> resolved = JaxrsSourceFiles.resolve(projectRoot,
                new ExtractionContext(overlapping, query -> null)).stream()
                .map(x -> JaxrsSourceFiles.relativize(projectRoot, x)).toList();

        assertThat(resolved).containsExactly("src/main/java/com/acme/A.java",
                "src/main/java/com/acme/A.java");
    }

    @Test
    @DisplayName("FR-025c — BOTH extractors mint that file's artifacts exactly ONCE")
    void bothExtractorsMintAnOverlappedFileExactlyOnce() throws IOException {
        write("src/main/java/com/acme/AccountResource.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/accounts") public class AccountResource { @GET public String list() { return null; } }
                """);
        write("src/main/java/com/acme/Api.java", """
                package com.acme;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath("/api") public class Api {}
                """);
        ProjectProfile overlapping = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java"),
                        "tests", List.of("src/main")), "gen-1");

        // Without de-duplication the coordinator receives each artifact twice under the SAME id and
        // silently merges them — the count looks right afterwards, which is exactly why this needs a
        // test at the extractor rather than downstream.
        //
        // NOTE on the fixture's realism: nested source roots are refused by auto-detection
        // (`ProjectRootInventory.refuseNestedRoots`) and reachable only through a hand-written
        // `retrieval-profile.yml`, whose overrides are not nesting-checked. No local corpus exhibits
        // the shape. A closer-to-life variant is two spellings of one directory — `src/main/java`
        // and `src/main/java/` — which the resolver's exact-string de-duplication passes through and
        // `JaxrsSourceFiles` then normalises to the same `Path`; this fixture covers both because the
        // guard it pins is the normalised-path de-duplication either shape needs.
        List<Artifact> endpoints = new JaxrsEndpointArtifactExtractor()
                .extract(projectRoot, new ExtractionContext(overlapping, query -> null));
        List<Artifact> applications = new JaxrsApplicationArtifactExtractor()
                .extract(projectRoot, new ExtractionContext(overlapping, query -> null));

        assertThat(endpoints).hasSize(1);
        assertThat(applications).hasSize(1);
        assertThat(endpoints).extracting(Artifact::id).doesNotHaveDuplicates();
        assertThat(applications).extracting(Artifact::id).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("nested package directories are walked, not just the top level")
    void nestedPackageDirectoriesAreWalked() throws IOException {
        write("src/main/java/a/b/c/d/Deep.java", "package a.b.c.d; class Deep {}");

        assertThat(resolved(p -> true)).containsExactly("src/main/java/a/b/c/d/Deep.java");
    }
}
