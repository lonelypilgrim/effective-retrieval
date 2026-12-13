package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 146: the additive nullable {@code contentMatch} field on {@link RankedResult} — canonical
 * storage, convenience-constructor defaulting to null, and field-drop-safe copiers.
 */
class RankedResultContentMatchTest {

    private static final ContentMatchEvidence EVIDENCE =
            new ContentMatchEvidence(ContentMatchRole.DEFINES, "concept_class");

    private static RankedResult canonical(ContentMatchEvidence contentMatch) {
        return new RankedResult("liquibase.changeset:c1", "liquibase.changeset:c1", "alice:1",
                "f.xml::alice:1", MatchPhase.CONTENT, 1, 1.0, List.of("contentToken"), "f.xml:L3",
                true, "match", Confidence.EXACT, List.of("concept_class"),
                "liquibase.changeset", "root", ModuleSource.DEFAULTED, null, contentMatch);
    }

    @Test
    void canonicalConstructorStoresContentMatch() {
        assertThat(canonical(EVIDENCE).contentMatch()).isEqualTo(EVIDENCE);
    }

    @Test
    void convenienceConstructorsDefaultContentMatchToNull() {
        RankedResult thirteenArg = new RankedResult("id:a", "id:a", "a", "a", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "", false, "x", Confidence.EXACT, List.of());
        RankedResult twelveArg = new RankedResult("id:b", "id:b", "b", "b", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "", false, "x", Confidence.EXACT);
        RankedResult elevenArg = new RankedResult("id:c", "id:c", "c", "c", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "", false, "x");
        RankedResult sevenArg = new RankedResult("id:d", "id:d", MatchPhase.EXACT, 1, 1.0, List.of("id"), "x");
        assertThat(thirteenArg.contentMatch()).isNull();
        assertThat(twelveArg.contentMatch()).isNull();
        assertThat(elevenArg.contentMatch()).isNull();
        assertThat(sevenArg.contentMatch()).isNull();
        assertThat(RankedResult.exact("id:e", "id:e", 1).contentMatch()).isNull();
    }

    @Test
    void withRankPreservesContentMatch() {
        RankedResult reranked = canonical(EVIDENCE).withRank(7);
        assertThat(reranked.rank()).isEqualTo(7);
        assertThat(reranked.contentMatch()).isEqualTo(EVIDENCE);
    }

    @Test
    void withConfidencePreservesContentMatch() {
        RankedResult recapped = canonical(EVIDENCE).withConfidence(Confidence.HEURISTIC);
        assertThat(recapped.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(recapped.contentMatch()).isEqualTo(EVIDENCE);
    }

    @Test
    void withContentMatchSetsItAndPreservesEverythingElse() {
        RankedResult base = canonical(null);
        assertThat(base.contentMatch()).isNull();
        RankedResult labelled = base.withContentMatch(EVIDENCE);
        assertThat(labelled.contentMatch()).isEqualTo(EVIDENCE);
        assertThat(labelled.id()).isEqualTo(base.id());
        assertThat(labelled.rank()).isEqualTo(base.rank());
        assertThat(labelled.score()).isEqualTo(base.score());
        assertThat(labelled.confidence()).isEqualTo(base.confidence());
        assertThat(labelled.matchedTokens()).isEqualTo(base.matchedTokens());
    }
}
