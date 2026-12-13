package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T032 (FR-016/FR-017, SC-007) — the TWO distinct exclusion timings asserted separately:
 * (1) {@code exclude:true} = pre-parse skip; (2) archived/rejected (default not-included) = post-classify
 * pre-build skip. Both → ZERO artifacts + {@code markdown.excluded}; {@code includeArchived/Rejected:true}
 * re-include them.
 */
class ExclusionPolicyTest {

    private static DocRule excludeRule(String pattern) {
        return new DocRule(pattern, new AntPathMatcher(pattern), null, null, false, null, true);
    }

    @Test
    void excludeTrueRuleIsAPreParseSkipWithZeroArtifacts() {
        MarkdownConfig config = MarkdownConfig.defaults(List.of(excludeRule("docs/internal/**")),
                false, false);
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/internal/secret.md",
                "# Secret\n\nbody\n", config);
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).containsExactly("markdown.excluded");
    }

    @Test
    void archivedIsExcludedByDefaultButIndexedWhenIncluded() {
        String src = "---\ntype: guide\nstatus: archived\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted excluded = MarkdownTestSupport.extract("docs/guides/old.md", src,
                MarkdownConfig.defaults(List.of(), false, false));
        assertThat(excluded.artifacts()).isEmpty();
        assertThat(excluded.codes()).contains("markdown.excluded");

        MarkdownTestSupport.Extracted included = MarkdownTestSupport.extract("docs/guides/old.md", src,
                MarkdownConfig.defaults(List.of(), true, false));
        assertThat(included.artifacts()).isNotEmpty();
        assertThat(included.byId("doc.section:docs/guides/old.md#h").fields().get("docStatus"))
                .isEqualTo("archived");
        assertThat(included.byId("doc.section:docs/guides/old.md#h").fields().get("docTrust"))
                .isEqualTo("ARCHIVED");
    }

    @Test
    void rejectedIsExcludedByDefaultButIndexedWhenIncluded() {
        String src = "---\ntype: adr\nstatus: rejected\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted excluded = MarkdownTestSupport.extract("docs/adr/r.md", src,
                MarkdownConfig.defaults(List.of(), false, false));
        assertThat(excluded.artifacts()).isEmpty();
        assertThat(excluded.codes()).contains("markdown.excluded");

        MarkdownTestSupport.Extracted included = MarkdownTestSupport.extract("docs/adr/r.md", src,
                MarkdownConfig.defaults(List.of(), false, true));
        assertThat(included.artifacts()).isNotEmpty();
        assertThat(included.byId("doc.section:docs/adr/r.md#h").fields().get("docStatus"))
                .isEqualTo("rejected");
    }

    @Test
    void excludeRuleTakesPrecedenceOverIncludeFlags() {
        // An exclude:true path rule skips the file even if includeArchived/includeRejected are true.
        MarkdownConfig config = MarkdownConfig.defaults(List.of(excludeRule("docs/internal/**")),
                true, true);
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/internal/x.md",
                "---\nstatus: archived\n---\n# H\n\nbody\n", config);
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).contains("markdown.excluded");
    }

    @Test
    void aRuleArchivedStatusIsAlsoExcludedByDefault() {
        // A profile rule that sets docStatus=archived is excluded by default (same post-classify timing).
        DocRule archiveRule = new DocRule("docs/legacy/**", new AntPathMatcher("docs/legacy/**"),
                DocKind.GUIDE, DocStatus.ARCHIVED, false, null, false);
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/legacy/old.md",
                "# Old\n\nbody\n", MarkdownConfig.defaults(List.of(archiveRule), false, false));
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).contains("markdown.excluded");
    }

    @Test
    void activeDocsAreNotExcluded() {
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/g.md",
                "# H\n\nbody\n", MarkdownConfig.defaults(List.of(), false, false));
        assertThat(r.artifacts()).isNotEmpty();
        assertThat(r.codes()).doesNotContain("markdown.excluded");
    }

    @Test
    void archivedFileIsStillParsedBeforeSkip() {
        // Distinguish timing (2) from (1): a malformed-frontmatter archived doc would not be classifiable
        // if it weren't parsed. Here, the archived status itself comes from frontmatter that MUST be read.
        String src = "---\nstatus: archived\n---\n# H\n\nbody\n";
        MarkdownTestSupport.Extracted r = MarkdownTestSupport.extract("docs/guides/a.md", src,
                MarkdownConfig.defaults(List.of(), false, false));
        // Zero artifacts but the file WAS parsed/classified (no exclude rule matched it).
        assertThat(r.artifacts()).isEmpty();
        assertThat(r.codes()).contains("markdown.excluded");
    }
}
