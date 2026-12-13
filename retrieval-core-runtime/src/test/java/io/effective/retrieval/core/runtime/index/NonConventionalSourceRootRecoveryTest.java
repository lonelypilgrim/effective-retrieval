package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Java sources that do NOT sit under one of the four conventional tails resolved ZERO roots, so
 * `java-source` matched every file and emitted no artifacts — while the index still reported
 * ok/FRESH. Measured on SWE-bench Multilingual: lombok (`src/core/`, Ant) and lucene
 * (`lucene/<module>/src/java/`, Gradle) both indexed at completeness 0.0020-0.0022, which is
 * 26 of that benchmark's 43 tasks.
 *
 * <p>The recovery is a LAST RESORT: it runs only when no other detector resolved a java root, so
 * it cannot change any project that already resolves one. It derives the root from the file's own
 * {@code package} declaration, which is the Java language's own statement of where its root is,
 * rather than adding guesses to {@link ConventionalSourceLayout}'s closed set of tails.
 */
class NonConventionalSourceRootRecoveryTest {
    @TempDir
    Path projectRoot;

    private ProjectProfile emptyProfile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "profile-hash");
    }

    private static void javaFile(Path root, String relative, String pkg, String type) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package " + pkg + ";\n\npublic class " + type + " {}\n");
    }

    @Test
    void recoversLombokStyleSrcCoreRoot() throws Exception {
        // lombok: src/core/lombok/core/AST.java declares `package lombok.core;`
        javaFile(projectRoot, "src/core/lombok/core/AST.java", "lombok.core", "AST");
        javaFile(projectRoot, "src/core/lombok/javac/HandlerLibrary.java", "lombok.javac", "HandlerLibrary");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source"))
                .as("src/core is the package root for lombok.core / lombok.javac")
                .containsExactly("src/core");
        assertThat(resolved.roots()).filteredOn(r -> r.path().equals("src/core"))
                .singleElement()
                .satisfies(r -> assertThat(r.origin()).isEqualTo("package-declaration"));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .contains("profile.source_root_recovered_from_package");
    }

    @Test
    void recoversLuceneStyleSrcJavaRootPerModule() throws Exception {
        // lucene: lucene/core/src/java/org/apache/lucene/index/IndexWriter.java
        javaFile(projectRoot, "lucene/core/src/java/org/apache/lucene/index/IndexWriter.java",
                "org.apache.lucene.index", "IndexWriter");
        javaFile(projectRoot, "lucene/facet/src/java/org/apache/lucene/facet/FacetsConfig.java",
                "org.apache.lucene.facet", "FacetsConfig");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source"))
                .containsExactlyInAnyOrder("lucene/core/src/java", "lucene/facet/src/java");
    }

    @Test
    void classifiesTestScopedRecoveredRoots() throws Exception {
        javaFile(projectRoot, "src/core/lombok/core/AST.java", "lombok.core", "AST");
        javaFile(projectRoot, "test/core/src/lombok/core/ASTTest.java", "lombok.core", "ASTTest");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source")).contains("src/core");
        assertThat(resolved.profile().sourceRoots().get("java.test")).contains("test/core/src");
    }

    @Test
    void addsNothingWhenEveryJavaFileIsAlreadyUnderAResolvedRoot() throws Exception {
        // The no-regression contract. Recovery is additive, so the guarantee is not "it never runs"
        // but "it adds nothing when the resolved roots already cover every Java file" -- which is
        // the overwhelmingly common case and the one every working repository is in.
        javaFile(projectRoot, "src/main/java/com/example/Ok.java", "com.example", "Ok");
        javaFile(projectRoot, "src/test/java/com/example/OkTest.java", "com.example", "OkTest");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source")).containsExactly("src/main/java");
        assertThat(resolved.roots()).noneMatch(r -> "package-declaration".equals(r.origin()));
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("profile.source_root_recovered_from_package");
    }

    @Test
    void recoversSourcesStrandedBesideAnUnrepresentativeConventionalRoot() throws Exception {
        // The case an emptiness gate CANNOT see, and the real shape of the lombok defect: two
        // trivial fixture directories under docker/shared/ resolve as conventional roots, so the
        // resolution is non-empty while the project's actual 1,686 sources under src/core stay
        // unindexed. Recovery must still fire for the stranded sources.
        javaFile(projectRoot, "docker/shared/classpath/src/main/java/Fixture.java", "", "Fixture");
        javaFile(projectRoot, "src/core/lombok/core/AST.java", "lombok.core", "AST");
        javaFile(projectRoot, "src/core/lombok/javac/HandlerLibrary.java", "lombok.javac", "HandlerLibrary");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source"))
                .as("the fixture root is kept AND the stranded real sources are recovered")
                .contains("docker/shared/classpath/src/main/java", "src/core");
        assertThat(resolved.diagnostics()).extracting(Diagnostic::code)
                .contains("profile.source_root_recovered_from_package");
    }

    @Test
    void ignoresFilesWhoseDirectoryDoesNotMatchTheirPackage() throws Exception {
        // A misplaced file must not fabricate a root by chopping segments that are not there.
        Path file = projectRoot.resolve("weird/Thing.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package totally.unrelated.deep.nesting;\npublic class Thing {}\n");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().getOrDefault("java.source", List.of()))
                .doesNotContain("weird");
    }

    @Test
    void recoversDefaultPackageRootAsTheDirectoryItself() throws Exception {
        Path file = projectRoot.resolve("scripts/Tool.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "public class Tool {}\n");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source")).contains("scripts");
    }
    /**
     * Feature 456 (FR-001): a default-package file directly at the project root used to derive the
     * root {@code ""}, and {@code ResolvedRoot} rejects a blank path, so index and source-search both
     * failed with "path is required". It is now refused the way a package-declared file whose root
     * would be the project root already was: one file is not evidence for scoping java-source to the
     * whole tree.
     */
    @Test
    void refusesARootLevelDefaultPackageFileAsAProjectRootRoot() throws Exception {
        Files.writeString(projectRoot.resolve("Only.java"), "public class Only { void needle() {} }\n");
        // A root-level package-info.java with no package statement takes the same branch.
        Files.writeString(projectRoot.resolve("package-info.java"), "/** Docs only. */\n");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.roots()).as("no root is derived from the root-level file")
                .noneMatch(r -> r.kind().name().startsWith("java."));
        assertThat(resolved.profile().sourceRoots().getOrDefault("java.source", List.of())).isEmpty();
    }

    @Test
    void keepsANestedDefaultPackageRootBesideARootLevelFile() throws Exception {
        Files.writeString(projectRoot.resolve("Only.java"), "public class Only {}\n");
        Path nested = projectRoot.resolve("lib/Tool.java");
        Files.createDirectories(nested.getParent());
        Files.writeString(nested, "public class Tool {}\n");

        ProjectProfileResolver.ResolvedProjectProfile resolved =
                new ProjectProfileResolver(new MavenProjectRootDetector())
                        .resolve(projectRoot, emptyProfile());

        assertThat(resolved.profile().sourceRoots().get("java.source")).containsExactly("lib");
        assertThat(resolved.roots()).filteredOn(r -> r.kind().name().startsWith("java."))
                .extracting(r -> r.path()).containsExactly("lib");
    }
}
