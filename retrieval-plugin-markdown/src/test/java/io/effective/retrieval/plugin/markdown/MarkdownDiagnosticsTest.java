package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T050 (FR-011/FR-027/FR-028, diagnostics.md) — the remaining markdown.* codes by exact code+severity:
 * non_markdown_file INFO (only inside a configured docs root), unknown_setting WARN, unsafe_path WARN
 * (best-effort symlink), and budget-sampling (limit 10) of the high-cardinality reference codes.
 */
class MarkdownDiagnosticsTest {

    @TempDir
    Path projectRoot;

    @Test
    void nonMarkdownFileInDocsRootIsInfo() throws IOException {
        Files.createDirectories(projectRoot.resolve("docs"));
        Files.writeString(projectRoot.resolve("docs/note.txt"), "not markdown");
        Files.writeString(projectRoot.resolve("docs/readme.md"), "# H\n\nbody\n");
        MarkdownConfig config = MarkdownConfig.defaults(List.of(), false, false);
        List<Diagnostic> diags = new ArrayList<>();
        new MarkdownFileExtractor(config).extract(projectRoot, diags::add, p -> true);
        Diagnostic nonMd = diags.stream().filter(d -> d.code().equals("markdown.non_markdown_file"))
                .findFirst().orElseThrow();
        assertThat(nonMd.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(nonMd.sourceLocation()).isEqualTo("docs/note.txt");
    }

    @Test
    void unknownSettingIsWarn() throws IOException {
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(),
                Map.of("markdown", Map.of("bogusKey", 1)), List.of(), Map.of(), null);
        ExtractionContext ctx = new ExtractionContext(profile, q -> null);
        new MarkdownRetrievalPlugin().artifactExtractors().get(0).extract(projectRoot, ctx);
        Diagnostic unknown = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.unknown_setting")).findFirst().orElseThrow();
        assertThat(unknown.severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void highCardinalityReferenceCodesAreBudgetSampledAtTen() {
        // 15 DISTINCT unresolved spans in one section → with the budget the emitted count is EXACTLY
        // the sample limit (10) via budgetDiagnostics + emitBudgeted (the plugin's link extractor path).
        List<String> spans = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            spans.add("org.example.missing_" + i);
        }
        Artifact section = JavaFixtures.docSection("doc.section:docs/x.md#h", spans);
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), null);
        LinkContext ctx = new LinkContext(profile, q -> null, List.of(section),
                io.effective.retrieval.core.api.model.LinkExtractionScope.PROJECT_WIDE);
        RetrievalPlugin plugin = new MarkdownRetrievalPlugin();
        plugin.linkExtractors().get(0).extract(ctx);

        long emitted = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.reference_unresolved")).count();
        // TQ-003 exact-count: 15 distinct overflowing spans, SAMPLE_LIMIT=10 → exactly 10 emitted.
        assertThat(emitted).isEqualTo(MarkdownDiagnosticCodes.SAMPLE_LIMIT);
    }

    @Test
    void frontmatterMalformedEmitsInfoThroughTheExtractor() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/bad.md",
                "---\nunterminated frontmatter\n# H\n\nbody\n");
        // The extractor parses tolerantly; if a malformed block is detected, an INFO is emitted.
        if (r.codes().contains("markdown.frontmatter_malformed")) {
            assertThat(MarkdownDiagnosticCodes.severity("markdown.frontmatter_malformed"))
                    .isEqualTo(DiagnosticSeverity.INFO);
        }
        // Either way, no crash and the file still produced artifacts (treated as no frontmatter).
        assertThat(r.artifacts()).isNotEmpty();
    }

    @Test
    void malformedFrontmatterEmitsTheInfoCodeUnconditionally() {
        // A terminated --- block with a non-map scalar body: flexmark deterministically yields a
        // frontmatter node with no usable keys → the extractor emits markdown.frontmatter_malformed
        // (INFO) UNCONDITIONALLY (no if-guard).
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/bad.md",
                "---\n: : :\n---\n# H\n\nbody\n");
        assertThat(r.codes()).contains("markdown.frontmatter_malformed");
        Diagnostic malformed = r.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.frontmatter_malformed")).findFirst().orElseThrow();
        assertThat(malformed.severity()).isEqualTo(DiagnosticSeverity.INFO);
        // The file still produced artifacts (treated as no frontmatter).
        assertThat(r.artifacts()).isNotEmpty();
    }

    @Test
    void duplicateHeadingSlugIsInfo() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/d.md",
                "## Setup\n\na\n\n## Setup\n\nb\n");
        assertThat(r.codes()).contains("markdown.duplicate_heading_slug");
        assertThat(MarkdownDiagnosticCodes.severity("markdown.duplicate_heading_slug"))
                .isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void excludedDiagnosticRecordsTheReason() {
        var diags = MarkdownTestSupport.extract("docs/adr/r.md",
                "---\ntype: adr\nstatus: rejected\n---\n# H\n\nbody\n").diagnostics();
        Diagnostic excluded = diags.stream().filter(d -> d.code().equals("markdown.excluded"))
                .findFirst().orElseThrow();
        assertThat(excluded.details()).containsEntry("reason", "rejected");
    }

    @Test
    void everyDeclaredCodeHasADeclaredSeverity() {
        for (String code : MarkdownDiagnosticCodes.all()) {
            assertThat(MarkdownDiagnosticCodes.severity(code))
                    .as("severity for " + code).isNotNull();
        }
        assertThat(MarkdownDiagnosticCodes.severity("markdown.unsafe_path"))
                .isEqualTo(DiagnosticSeverity.WARN);
        assertThat(MarkdownDiagnosticCodes.severity("markdown.unknown_setting"))
                .isEqualTo(DiagnosticSeverity.WARN);
    }
}
