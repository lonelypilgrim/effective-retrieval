package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T029 (FR-012/FR-016, SC-005) — the PURE 3-layer classifier: first-match-wins, partial override,
 * docStatusFromFrontmatter (present/absent→default), exclude, rules-beat-frontmatter,
 * frontmatter-beats-path. Exact kind/status/trust.
 */
class DocClassifierTest {

    private static DocRule rule(String pattern, DocKind kind, DocStatus status,
            boolean fromFrontmatter, DocStatus statusDefault, boolean exclude) {
        return new DocRule(pattern, new AntPathMatcher(pattern), kind, status, fromFrontmatter,
                statusDefault, exclude);
    }

    @Test
    void firstMatchingRuleWins() {
        List<DocRule> rules = List.of(
                rule("docs/**", DocKind.GUIDE, DocStatus.ACTIVE, false, null, false),
                rule("docs/**", DocKind.ADR, DocStatus.ACCEPTED, false, null, false));
        DocMetadata m = DocClassifier.classify("docs/x.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE);
        assertThat(m.status()).isEqualTo(DocStatus.ACTIVE);
        assertThat(m.trust()).isEqualTo(DocTrust.VERIFIED);
    }

    @Test
    void partialOverrideStatusOnlyRuleKeepsAutoDetectedKind() {
        // A status-only rule over a docs/adr/** path keeps the auto-detected adr kind.
        List<DocRule> rules = List.of(rule("docs/adr/**", null, DocStatus.ACCEPTED, false, null, false));
        DocMetadata m = DocClassifier.classify("docs/adr/0001.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.ADR); // auto-detected from path
        assertThat(m.status()).isEqualTo(DocStatus.ACCEPTED); // from the rule
        assertThat(m.trust()).isEqualTo(DocTrust.DECIDED);
    }

    @Test
    void docStatusFromFrontmatterUsesFrontmatterWhenPresent() {
        List<DocRule> rules = List.of(
                rule("docs/**", DocKind.ADR, null, true, DocStatus.DRAFT, false));
        DocMetadata present = DocClassifier.classify("docs/x.md", Map.of("status", "accepted"), "",
                rules, DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(present.status()).isEqualTo(DocStatus.ACCEPTED);
        DocMetadata absent = DocClassifier.classify("docs/x.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(absent.status()).isEqualTo(DocStatus.DRAFT); // falls back to docStatusDefault
    }

    @Test
    void excludeRuleStopsAndMarksExcluded() {
        List<DocRule> rules = List.of(rule("docs/internal/**", null, null, false, null, true));
        DocMetadata m = DocClassifier.classify("docs/internal/x.md", Map.of(), "", rules,
                DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.excluded()).isTrue();
    }

    @Test
    void rulesBeatFrontmatter() {
        List<DocRule> rules = List.of(rule("docs/**", DocKind.GUIDE, null, false, null, false));
        DocMetadata m = DocClassifier.classify("docs/x.md", Map.of("type", "proposal"), "", rules,
                DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE); // rule wins over frontmatter type:proposal
    }

    @Test
    void frontmatterBeatsPath() {
        // No rule; frontmatter type:research under a guide path → research.
        DocMetadata m = DocClassifier.classify("docs/guides/x.md", Map.of("type", "research"), "",
                List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.RESEARCH); // frontmatter wins over path auto-detect (guide)
    }

    @Test
    void frontmatterSupersededBySetsStatusSuperseded() {
        DocMetadata m = DocClassifier.classify("docs/adr/0035.md",
                Map.of("type", "adr", "superseded_by", "docs/adr/0042.md"), "", List.of(),
                DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.status()).isEqualTo(DocStatus.SUPERSEDED);
        assertThat(m.trust()).isEqualTo(DocTrust.SUPERSEDED);
        assertThat(m.supersededByTargetPath()).isEqualTo("docs/adr/0042.md");
    }

    @Test
    void docStatusFromFrontmatterWithoutDefaultFallsToConfigDefault() {
        List<DocRule> rules = List.of(rule("docs/**", DocKind.ADR, null, true, null, false));
        DocMetadata m = DocClassifier.classify("docs/x.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.DRAFT); // config default = draft
        assertThat(m.status()).isEqualTo(DocStatus.DRAFT);
    }

    @Test
    void onlyTheFirstMatchingRuleAppliesEvenIfLaterRulesWouldExclude() {
        List<DocRule> rules = List.of(
                rule("docs/x.md", DocKind.GUIDE, DocStatus.ACTIVE, false, null, false),
                rule("docs/**", null, null, false, null, true)); // would exclude, but never reached
        DocMetadata m = DocClassifier.classify("docs/x.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.excluded()).isFalse();
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE);
    }

    @Test
    void frontmatterSupersededByOverridesAFrontmatterStatus() {
        DocMetadata m = DocClassifier.classify("docs/adr/x.md",
                Map.of("type", "adr", "status", "accepted", "superseded_by", "docs/adr/y.md"), "",
                List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.status()).isEqualTo(DocStatus.SUPERSEDED); // superseded_by wins over status:accepted
        assertThat(m.trust()).isEqualTo(DocTrust.SUPERSEDED);
    }

    @Test
    void adrStatusScanRunsWhenNoRuleOrFrontmatterStatus() {
        // No frontmatter status; an auto-detected ADR → the ## Status scan supplies accepted.
        DocMetadata m = DocClassifier.classify("docs/adr/0001.md", Map.of(),
                "# Decision\n\n## Status\n\nAccepted\n", List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.ADR);
        assertThat(m.status()).isEqualTo(DocStatus.ACCEPTED);
        assertThat(m.trust()).isEqualTo(DocTrust.DECIDED);
    }

    @Test
    void adrStatusScanIsNotRunForNonAdrKinds() {
        // A guide with a "## Status\nAccepted" body must NOT pick up ADR status — defaults apply.
        DocMetadata m = DocClassifier.classify("docs/guides/g.md", Map.of(),
                "# G\n\n## Status\n\nAccepted\n", List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE);
        assertThat(m.status()).isEqualTo(DocStatus.ACTIVE);
    }

    @Test
    void dateAndTagsFlowFromFrontmatter() {
        DocMetadata m = DocClassifier.classify("docs/guides/g.md",
                Map.of("date", "2026-06-08", "tags", "jpa,locking"), "", List.of(), DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.docDate()).isEqualTo("2026-06-08");
        assertThat(m.docTags()).containsExactly("jpa", "locking");
    }

    @Test
    void unknownFrontmatterTypeIsKeptAsLiteralKindWithUnknownEnum() {
        DocMetadata m = DocClassifier.classify("docs/guides/g.md", Map.of("type", "videoguide"), "",
                List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kindLiteral()).isEqualTo("videoguide");
        assertThat(m.kind()).isEqualTo(DocKind.UNKNOWN);
        assertThat(m.trust()).isEqualTo(DocTrust.INFORMATIONAL);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "adr frontmatter status {0} -> trust {1}")
    @org.junit.jupiter.params.provider.CsvSource({
            "accepted,DECIDED",
            "draft,PROPOSED",
            "proposed,PROPOSED",
            "rejected,INFORMATIONAL",
            "superseded,SUPERSEDED",
            "deprecated,HISTORICAL",
            "archived,ARCHIVED"
    })
    void adrFrontmatterStatusDrivesTheDerivedTrust(String status, String expectedTrust) {
        DocMetadata m = DocClassifier.classify("docs/adr/x.md",
                Map.of("type", "adr", "status", status), "", List.of(), DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.status().value()).isEqualTo(status);
        assertThat(m.trust().name()).isEqualTo(expectedTrust);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "guide status {0} -> trust {1}")
    @org.junit.jupiter.params.provider.CsvSource({
            "active,VERIFIED",
            "draft,INFORMATIONAL",
            "deprecated,HISTORICAL",
            "archived,ARCHIVED",
            "superseded,SUPERSEDED"
    })
    void guideStatusDrivesTheDerivedTrust(String status, String expectedTrust) {
        DocMetadata m = DocClassifier.classify("docs/guides/g.md",
                Map.of("type", "guide", "status", status), "", List.of(), DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.trust().name()).isEqualTo(expectedTrust);
    }

    @Test
    void defaultsApplyWhenNothingMatches() {
        DocMetadata m = DocClassifier.classify("notes/random.md", Map.of(), "", List.of(),
                DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.UNKNOWN);
        assertThat(m.status()).isEqualTo(DocStatus.ACTIVE);
        assertThat(m.trust()).isEqualTo(DocTrust.INFORMATIONAL);
    }

    @Test
    void nullFrontmatterMapIsHandledSafely() {
        DocMetadata m = DocClassifier.classify("README.md", null, "", List.of(), DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.README);
        assertThat(m.docTags()).isEmpty();
        assertThat(m.docDate()).isNull();
    }

    @Test
    void blankFrontmatterValuesAreIgnored() {
        DocMetadata m = DocClassifier.classify("docs/guides/g.md",
                Map.of("type", "  ", "status", "  ", "date", "  "), "", List.of(), DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        // Blank type/status fall through to path auto-detect (guide) + default active; blank date → null.
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE);
        assertThat(m.status()).isEqualTo(DocStatus.ACTIVE);
        assertThat(m.docDate()).isNull();
    }

    @Test
    void configDefaultKindAppliesWhenPathIsUnknownAndNoFrontmatter() {
        DocMetadata m = DocClassifier.classify("notes/x.md", Map.of(), "", List.of(), DocKind.WIKI,
                DocStatus.DRAFT);
        assertThat(m.kind()).isEqualTo(DocKind.WIKI);
        assertThat(m.status()).isEqualTo(DocStatus.DRAFT);
    }

    @Test
    void backslashSupersededByPathIsNormalizedToForwardSlash() {
        DocMetadata m = DocClassifier.classify("docs/adr/x.md",
                Map.of("type", "adr", "superseded_by", "docs\\adr\\y.md"), "", List.of(),
                DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.supersededByTargetPath()).isEqualTo("docs/adr/y.md");
    }

    @Test
    void aRuleSettingBothKindAndStatusAppliesBoth() {
        List<DocRule> rules = List.of(rule("docs/**", DocKind.GUIDE, DocStatus.DEPRECATED, false, null,
                false));
        DocMetadata m = DocClassifier.classify("docs/x.md", Map.of(), "", rules, DocKind.UNKNOWN,
                DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.GUIDE);
        assertThat(m.status()).isEqualTo(DocStatus.DEPRECATED);
        assertThat(m.trust()).isEqualTo(DocTrust.HISTORICAL);
    }

    @Test
    void aRuleSettingNeitherKindNorStatusFallsThroughBothDimensions() {
        // A neutral rule (matches but sets nothing) → kind/status from later layers.
        List<DocRule> rules = List.of(rule("docs/adr/**", null, null, false, null, false));
        DocMetadata m = DocClassifier.classify("docs/adr/0001.md", Map.of("status", "accepted"), "",
                rules, DocKind.UNKNOWN, DocStatus.ACTIVE);
        assertThat(m.kind()).isEqualTo(DocKind.ADR); // path auto-detect
        assertThat(m.status()).isEqualTo(DocStatus.ACCEPTED); // frontmatter
    }

    @Test
    void frontmatterStatusBeatsPathButNotRule() {
        // No rule status; frontmatter status accepted under an adr path → accepted.
        DocMetadata m = DocClassifier.classify("docs/adr/x.md", Map.of("status", "draft"),
                "## Status\nAccepted\n", List.of(), DocKind.UNKNOWN, DocStatus.ACTIVE);
        // Frontmatter draft wins over the body ## Status scan.
        assertThat(m.status()).isEqualTo(DocStatus.DRAFT);
    }
}
