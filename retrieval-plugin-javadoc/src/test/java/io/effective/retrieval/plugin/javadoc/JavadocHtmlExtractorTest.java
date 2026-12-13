package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Discovery + read-path coverage of {@link JavadocHtmlExtractor} (FR-017/FR-018/FR-021): the
 * content-path parse, pruned build dirs are skipped, the acceptor predicate is honored, deterministic
 * sorted file order, and that a configured target/site/apidocs descends into the pruned target/ dir.
 */
class JavadocHtmlExtractorTest {

    @TempDir
    Path projectRoot;

    private static final String CLASS_PAGE = """
            <!DOCTYPE html>
            <html><head><meta name="generator" content="javadoc/ClassWriter"><title>Doc</title></head>
            <body>
            <ul class="sub-nav-list"><li><a href="package-summary.html">com.example</a></li></ul>
            <section class="class-description" id="class-description">
            <div class="type-signature"><span class="element-name type-name-label">Doc</span></div>
            <div class="block">Body.</div>
            </section>
            </body></html>
            """;

    private JavadocHtmlExtractor extractor() {
        return new JavadocHtmlExtractor(JavadocHtmlExtractor.DEFAULT_ROOTS, 5000, 2000, 2_000_000L);
    }

    private void writePage(String relativePath) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, CLASS_PAGE);
    }

    @Test
    void contentPathParsesAClassPage() {
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = extractor().extractFromContent("apidocs/com/example/Doc.html",
                CLASS_PAGE.getBytes(StandardCharsets.UTF_8), diags::add);
        assertThat(artifacts).extracting(Artifact::id).containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void targetSiteApidocsRootIsDiscoveredDespiteTargetBeingPruned() throws Exception {
        writePage("target/site/apidocs/com/example/Doc.html");
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = extractor().extract(projectRoot, diags::add, p -> true);
        assertThat(artifacts).extracting(Artifact::id).contains("javadoc.class:com.example.Doc");
    }

    @Test
    void apidocsUnderAPrunedBuildDirIsNotDiscovered() throws Exception {
        // An apidocs/ nested under build/ (a pruned dir, not the target/site exception) is skipped.
        writePage("build/apidocs/com/example/Doc.html");
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = extractor().extract(projectRoot, diags::add, p -> true);
        assertThat(artifacts).isEmpty();
        assertThat(diags).anyMatch(d -> d.code().equals(JavadocDiagnosticCodes.NO_ROOTS_MATCH));
    }

    @Test
    void acceptorPredicateCanExcludeAFile() throws Exception {
        writePage("apidocs/com/example/Doc.html");
        List<Diagnostic> diags = new ArrayList<>();
        // Reject everything → no artifacts, no_roots_match.
        List<Artifact> artifacts = extractor().extract(projectRoot, diags::add, p -> false);
        assertThat(artifacts).isEmpty();
        assertThat(diags).anyMatch(d -> d.code().equals(JavadocDiagnosticCodes.NO_ROOTS_MATCH));
    }

    @Test
    void filesAreVisitedInDeterministicSortedRelativePathOrder() throws Exception {
        Path aaa = projectRoot.resolve("apidocs/com/example/Aaa.html");
        Path bbb = projectRoot.resolve("apidocs/com/example/Bbb.html");
        Files.createDirectories(aaa.getParent());
        Files.writeString(aaa, CLASS_PAGE.replace("Doc", "Aaa"));
        Files.writeString(bbb, CLASS_PAGE.replace("Doc", "Bbb"));

        List<Diagnostic> d1 = new ArrayList<>();
        List<String> run1 = extractor().extract(projectRoot, d1::add, p -> true)
                .stream().map(Artifact::sourceLocation).toList();
        List<String> run2 = extractor().extract(projectRoot, new ArrayList<Diagnostic>()::add, p -> true)
                .stream().map(Artifact::sourceLocation).toList();
        assertThat(run1).isEqualTo(run2);
        assertThat(run1).isSorted();
        assertThat(run1).contains("apidocs/com/example/Aaa.html", "apidocs/com/example/Bbb.html");
    }

    @Test
    void apidocsUnderTheClaudeCodeWorktreeIsNotDiscovered() throws Exception {
        // apidocs/ nested in Claude Code's worktree dir (.claude/, a pruned dir) is skipped by the walk.
        writePage(".claude/worktrees/amazing-bassi/apidocs/com/example/Doc.html");
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> artifacts = extractor().extract(projectRoot, diags::add, p -> true);
        assertThat(artifacts).isEmpty();
        assertThat(diags).anyMatch(d -> d.code().equals(JavadocDiagnosticCodes.NO_ROOTS_MATCH));
    }
}
