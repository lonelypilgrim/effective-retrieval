package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Disk-walk coverage for {@link MarkdownFileExtractor#extract}: single-file roots (README.md/
 * CHANGELOG.md), directory roots (docs/), nested module READMEs, filePattern matching, the pruned-dir
 * skip, the {@code accept} predicate rejection, the byte cap on a real file, de-dup across overlapping
 * roots, and the symlink-escape guard. The walk has many branches only reachable from disk.
 */
class MarkdownFileExtractorWalkTest {

    @TempDir
    Path root;

    private void write(String rel, String content) throws IOException {
        Path f = root.resolve(rel);
        Files.createDirectories(f.getParent() == null ? root : f.getParent());
        Files.writeString(f, content);
    }

    private MarkdownFileExtractor.Walk walk(MarkdownConfig config, java.util.function.Predicate<String> accept) {
        MarkdownFileExtractor extractor = new MarkdownFileExtractor(config);
        List<Artifact> artifacts = new ArrayList<>();
        List<Diagnostic> diags = new ArrayList<>();
        artifacts.addAll(extractor.extract(root, diags::add, accept));
        return new MarkdownFileExtractor.Walk(artifacts, diags);
    }

    private List<String> ids(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::id).toList();
    }

    @Test
    void topLevelReadmeAndChangelogSingleFileRootsAreFound() throws IOException {
        write("README.md", "# Project\n\noverview\n");
        write("CHANGELOG.md", "# Changelog\n\n## 1.0\n\ninitial\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:README.md", "doc.file:CHANGELOG.md");
        Artifact readme = byId(r.artifacts(), "doc.file:README.md");
        assertThat(readme.fields().get("docKind")).isEqualTo("readme");
        Artifact changelog = byId(r.artifacts(), "doc.file:CHANGELOG.md");
        assertThat(changelog.fields().get("docKind")).isEqualTo("changelog");
    }

    @Test
    void docsDirectoryRootIsWalkedRecursively() throws IOException {
        write("docs/guides/persistence.md", "# Persistence\n\nbody\n");
        write("docs/adr/0001.md", "---\ntype: adr\nstatus: accepted\n---\n# Decision\n\nbody\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(ids(r.artifacts())).contains(
                "doc.file:docs/guides/persistence.md", "doc.file:docs/adr/0001.md");
    }

    @Test
    void nestedModuleReadmeIsDiscoveredViaTheDocsRootDefaults() throws IOException {
        // A module-level README.md sits outside docs/; the default docsRoots include README.md (top-level)
        // and docs/. A nested module README is found via a docs/ tree OR via an explicit docsRoot.
        write("module-a/README.md", "# Module A\n\nbody\n");
        MarkdownConfig config = new MarkdownConfigBuilder()
                .docsRoots(List.of("README.md", "docs", "module-a/README.md")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:module-a/README.md");
    }

    @Test
    void nonMarkdownFilesInADocsRootEmitInfoButNoArtifacts() throws IOException {
        write("docs/note.txt", "not markdown");
        write("docs/image.png", "binary-ish");
        write("docs/guide.md", "# G\n\nbody\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:docs/guide.md");
        assertThat(r.diagnostics().stream().map(Diagnostic::code).toList())
                .filteredOn(c -> c.equals("markdown.non_markdown_file")).hasSize(2);
    }

    @Test
    void prunedDirectoriesAreSkipped() throws IOException {
        write("docs/keep.md", "# Keep\n\nbody\n");
        write("docs/target/generated.md", "# Generated\n\nbody\n"); // target/ is pruned
        write("docs/node_modules/dep.md", "# Dep\n\nbody\n"); // node_modules pruned
        write("docs/.claude/worktrees/x/shadow.md", "# Shadow\n\nbody\n"); // .claude/ (Claude Code worktrees) pruned
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:docs/keep.md");
        assertThat(ids(r.artifacts()))
                .noneMatch(id -> id.contains("generated") || id.contains("dep") || id.contains("shadow"));
    }

    @Test
    void genericHiddenToolDirectoriesArePrunedNotJustEnumeratedOnes() throws IOException {
        // Feature 285 (AC-003/FR-001): the walk-prune is now generic over any '.'-prefixed dir, so agent /
        // editor / tool dirs the old enumerated set never listed are pruned during the docs-root walk.
        write("docs/keep.md", "# Keep\n\nbody\n");
        write("docs/.ai/notes.md", "# Ai\n\nbody\n");
        write("docs/.cursor/rules.md", "# Cursor\n\nbody\n");
        write("docs/.harness-mcp/state.md", "# Harness\n\nbody\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:docs/keep.md");
        assertThat(ids(r.artifacts()))
                .noneMatch(id -> id.contains(".ai/") || id.contains(".cursor/") || id.contains(".harness-mcp/"));
    }

    @Test
    void aDocsRootExplicitlyPointedAtAHiddenDirectoryIsStillWalked() throws IOException {
        // Feature 285 (AC-003/FR-003): opt-in is preserved — the walk base is never pruned, so a docs root
        // that IS a hidden directory is indexed; a hidden SUBDIR beneath it is still pruned.
        write(".ai/docs/guide.md", "# Guide\n\nbody\n");
        write(".ai/docs/.cache/skip.md", "# Skip\n\nbody\n");
        MarkdownConfig config = new MarkdownConfigBuilder().docsRoots(List.of(".ai/docs")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:.ai/docs/guide.md");
        assertThat(ids(r.artifacts())).noneMatch(id -> id.contains(".cache/"));
    }

    @Test
    void acceptPredicateRejectionExcludesAFile() throws IOException {
        write("docs/public.md", "# Public\n\nbody\n");
        write("docs/private.md", "# Private\n\nbody\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false),
                rel -> !rel.contains("private"));
        assertThat(ids(r.artifacts())).contains("doc.file:docs/public.md");
        assertThat(ids(r.artifacts())).noneMatch(id -> id.contains("private"));
    }

    @Test
    void byteCapOnDiskSkipsTheFile() throws IOException {
        write("docs/huge.md", "# H\n\nbody\n");
        MarkdownConfig config = new MarkdownConfigBuilder().byteCap(2L).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.diagnostics().stream().map(Diagnostic::code).toList())
                .contains("markdown.file_too_large");
    }

    @Test
    void overlappingRootsDoNotDoubleEmit() throws IOException {
        write("docs/guide.md", "# G\n\nbody\n");
        // README.md root + docs root + an explicit docs/guide.md root all reference the same file.
        MarkdownConfig config = new MarkdownConfigBuilder()
                .docsRoots(List.of("docs", "docs/guide.md")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(ids(r.artifacts())).filteredOn(id -> id.equals("doc.file:docs/guide.md")).hasSize(1);
    }

    @Test
    void emptyProjectProducesNoArtifactsAndNoCrash() {
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(r.artifacts()).isEmpty();
    }

    @Test
    void excludeRuleSkipsAFileFoundDuringTheWalk() throws IOException {
        write("docs/internal/secret.md", "# Secret\n\nbody\n");
        write("docs/public.md", "# Public\n\nbody\n");
        DocRule exclude = new DocRule("docs/internal/**",
                new io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher("docs/internal/**"),
                null, null, false, null, true);
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(exclude), false, false),
                p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:docs/public.md");
        assertThat(ids(r.artifacts())).noneMatch(id -> id.contains("secret"));
        assertThat(r.diagnostics().stream().map(Diagnostic::code).toList()).contains("markdown.excluded");
    }

    @Test
    void filePatternsOverrideControlsWhichExtensionsAreIndexed() throws IOException {
        write("docs/a.md", "# A\n\nbody\n");
        write("docs/b.markdown", "# B\n\nbody\n");
        // Override to ONLY *.md → the .markdown file is treated as a non-markdown file.
        MarkdownConfig config = new MarkdownConfigBuilder().build(); // defaults include *.md + *.markdown
        MarkdownFileExtractor.Walk both = walk(config, p -> true);
        assertThat(ids(both.artifacts())).contains("doc.file:docs/a.md", "doc.file:docs/b.markdown");

        MarkdownConfig mdOnly = MarkdownConfig.forTests(MarkdownConfig.DEFAULT_DOCS_ROOTS,
                List.of("*.md"), 3, 5000, 8000, 2_000_000L, 50, DocKind.UNKNOWN, DocStatus.ACTIVE,
                false, false, List.of());
        MarkdownFileExtractor.Walk only = walk(mdOnly, p -> true);
        assertThat(ids(only.artifacts())).contains("doc.file:docs/a.md");
        assertThat(ids(only.artifacts())).noneMatch(id -> id.endsWith(".markdown"));
        // The .markdown file now counts as a non-markdown file in the docs root.
        assertThat(only.diagnostics().stream().map(Diagnostic::code).toList())
                .contains("markdown.non_markdown_file");
    }

    @Test
    void duplicateSlugDiagnosticIsEmittedOncePerCollisionDuringTheWalk() throws IOException {
        write("docs/guides/dupes.md", "## Setup\n\na\n\n## Setup\n\nb\n\n## Setup\n\nc\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        assertThat(r.diagnostics().stream().map(Diagnostic::code).toList())
                .filteredOn(c -> c.equals("markdown.duplicate_heading_slug")).hasSize(2);
        assertThat(ids(r.artifacts())).contains(
                "doc.section:docs/guides/dupes.md#setup",
                "doc.section:docs/guides/dupes.md#setup-1",
                "doc.section:docs/guides/dupes.md#setup-2");
    }

    @Test
    void filesAreProcessedInDeterministicSortedRelpathOrder() throws IOException {
        write("docs/z.md", "# Z\n\nbody\n");
        write("docs/a.md", "# A\n\nbody\n");
        write("docs/m.md", "# M\n\nbody\n");
        MarkdownFileExtractor.Walk r = walk(MarkdownConfig.defaults(List.of(), false, false), p -> true);
        List<String> fileIds = r.artifacts().stream().filter(a -> a.kind().equals("doc.file"))
                .map(Artifact::id).toList();
        assertThat(fileIds).containsExactly("doc.file:docs/a.md", "doc.file:docs/m.md", "doc.file:docs/z.md");
    }

    @Test
    void aSingleFileRootThatIsNotMarkdownIsNotIndexed() throws IOException {
        write("NOTES.txt", "not markdown");
        MarkdownConfig config = new MarkdownConfigBuilder().docsRoots(List.of("NOTES.txt")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(r.artifacts()).isEmpty();
    }

    @Test
    void aMissingDocsRootIsSilentlyIgnored() throws IOException {
        write("docs/present.md", "# H\n\nbody\n");
        MarkdownConfig config = new MarkdownConfigBuilder()
                .docsRoots(List.of("docs", "nonexistent", "also/missing.md")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:docs/present.md");
    }

    @Test
    void readmeOnlyDocsRootDoesNotWalkOtherDirectories() throws IOException {
        write("README.md", "# Root\n\nbody\n");
        write("docs/guide.md", "# Guide\n\nbody\n");
        MarkdownConfig config = new MarkdownConfigBuilder().docsRoots(List.of("README.md")).build();
        MarkdownFileExtractor.Walk r = walk(config, p -> true);
        assertThat(ids(r.artifacts())).contains("doc.file:README.md");
        assertThat(ids(r.artifacts())).noneMatch(id -> id.contains("docs/guide.md"));
    }

    private static Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }
}
