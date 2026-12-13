package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T030 (FR-018) — every auto-detect path rule + the ADR {@code ## Status} scan + unmatched→unknown.
 * Exact docKind/docStatus.
 */
class BuiltinDocRulesTest {

    @Test
    void everyAutoDetectRuleMapsToTheExpectedKind() {
        assertThat(BuiltinDocRules.detectKind("docs/adr/0001.md")).isEqualTo(DocKind.ADR);
        assertThat(BuiltinDocRules.detectKind("docs/decisions/0001.md")).isEqualTo(DocKind.ADR);
        assertThat(BuiltinDocRules.detectKind("docs/proposals/p.md")).isEqualTo(DocKind.PROPOSAL);
        assertThat(BuiltinDocRules.detectKind("rfcs/001.md")).isEqualTo(DocKind.PROPOSAL);
        assertThat(BuiltinDocRules.detectKind("docs/research/spike.md")).isEqualTo(DocKind.RESEARCH);
        assertThat(BuiltinDocRules.detectKind("docs/guides/g.md")).isEqualTo(DocKind.GUIDE);
        assertThat(BuiltinDocRules.detectKind("docs/user-guide/g.md")).isEqualTo(DocKind.GUIDE);
        assertThat(BuiltinDocRules.detectKind("docs/specs/s.md")).isEqualTo(DocKind.SPEC);
        assertThat(BuiltinDocRules.detectKind("docs/wiki/w.md")).isEqualTo(DocKind.WIKI);
        assertThat(BuiltinDocRules.detectKind("CHANGELOG.md")).isEqualTo(DocKind.CHANGELOG);
        assertThat(BuiltinDocRules.detectKind("module/CHANGELOG.md")).isEqualTo(DocKind.CHANGELOG);
        assertThat(BuiltinDocRules.detectKind("README.md")).isEqualTo(DocKind.README);
        assertThat(BuiltinDocRules.detectKind("module/README.md")).isEqualTo(DocKind.README);
        // catch-all docs/**/*.md → guide.
        assertThat(BuiltinDocRules.detectKind("docs/misc/notes.md")).isEqualTo(DocKind.GUIDE);
    }

    @Test
    void unmatchedPathIsUnknown() {
        assertThat(BuiltinDocRules.detectKind("notes/random.md")).isEqualTo(DocKind.UNKNOWN);
        assertThat(BuiltinDocRules.detectKind("src/main/java/Foo.java")).isEqualTo(DocKind.UNKNOWN);
    }

    @Test
    void adrStatusScanReadsTheStatusHeading() {
        assertThat(BuiltinDocRules.scanAdrStatus("# Title\n\n## Status\n\nAccepted\n"))
                .isEqualTo(DocStatus.ACCEPTED);
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nRejected\n"))
                .isEqualTo(DocStatus.REJECTED);
        assertThat(BuiltinDocRules.scanAdrStatus("# Status\nSuperseded by 0042\n"))
                .isEqualTo(DocStatus.SUPERSEDED);
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nDraft\n"))
                .isEqualTo(DocStatus.DRAFT);
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nProposed\n"))
                .isEqualTo(DocStatus.PROPOSED);
        assertThat(BuiltinDocRules.scanAdrStatus("## status\nACCEPTED\n")) // case-insensitive
                .isEqualTo(DocStatus.ACCEPTED);
    }

    @Test
    void adrStatusScanReturnsNullWhenNoStatusHeadingOrWord() {
        assertThat(BuiltinDocRules.scanAdrStatus("# Title\n\nbody only\n")).isNull();
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\n\n(no recognized word)\n")).isNull();
        assertThat(BuiltinDocRules.scanAdrStatus("")).isNull();
        assertThat(BuiltinDocRules.scanAdrStatus(null)).isNull();
    }

    @Test
    void adrStatusScanPrefersTheStatusSectionNotALaterMention() {
        // The recognized word is read from the window after the Status heading, bounded by the next
        // heading — a later "Rejected" in a different section does not leak in.
        String body = "# Title\n\n## Status\n\nAccepted\n\n## Consequences\n\nWe rejected alternatives.\n";
        assertThat(BuiltinDocRules.scanAdrStatus(body)).isEqualTo(DocStatus.ACCEPTED);
    }

    @Test
    void adrStatusScanWorksWithAnH1StatusHeading() {
        assertThat(BuiltinDocRules.scanAdrStatus("# Status\nProposed\n")).isEqualTo(DocStatus.PROPOSED);
    }

    @Test
    void everyAutoDetectPatternIsAnExplicitRule() {
        // Pin the rule set size + ordering invariant (catch-all last).
        assertThat(BuiltinDocRules.RULES).isNotEmpty();
        assertThat(BuiltinDocRules.RULES.get(BuiltinDocRules.RULES.size() - 1).kind())
                .isEqualTo(DocKind.GUIDE); // docs/**/*.md catch-all is last
    }

    @Test
    void moreSpecificAdrPathsWinOverTheCatchAll() {
        // docs/adr/** is evaluated before the docs/**/*.md guide catch-all.
        assertThat(BuiltinDocRules.detectKind("docs/adr/sub/0001.md")).isEqualTo(DocKind.ADR);
        assertThat(BuiltinDocRules.detectKind("docs/proposals/sub/p.md")).isEqualTo(DocKind.PROPOSAL);
        assertThat(BuiltinDocRules.detectKind("docs/research/sub/s.md")).isEqualTo(DocKind.RESEARCH);
    }

    @Test
    void nestedReadmeAndChangelogAreDetected() {
        assertThat(BuiltinDocRules.detectKind("module-a/sub/README.md")).isEqualTo(DocKind.README);
        assertThat(BuiltinDocRules.detectKind("module-b/CHANGELOG.md")).isEqualTo(DocKind.CHANGELOG);
    }

    @Test
    void adrStatusScanHandlesMixedCaseStatusWords() {
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nSUPERSEDED by 0042\n"))
                .isEqualTo(DocStatus.SUPERSEDED);
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nDRAFT\n")).isEqualTo(DocStatus.DRAFT);
    }

    @Test
    void supersededIsCheckedBeforeOtherWordsInTheStatusWindow() {
        // "superseded" is the most specific; it wins even if the window also mentions accept-like text.
        assertThat(BuiltinDocRules.scanAdrStatus("## Status\nSuperseded (was Accepted)\n"))
                .isEqualTo(DocStatus.SUPERSEDED);
    }
}
