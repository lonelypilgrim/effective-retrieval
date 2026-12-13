package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Fixture tests for {@link ModelLicenceRegister} — feature 360 (ROADMAP #226).
 *
 * <p>The live board contains no violation of this gate, and it must not: the whole point is that a
 * ranked row naming an unresolved model never lands. So every negative case is here, on fixtures,
 * where it survives the board being rewritten. {@link ModelLicenceGateTest} asserts the live tree
 * is clean; this class asserts the instrument can tell.
 */
class ModelLicenceRegisterTest {

    private static final String HEAD = ModelLicenceRegister.HEADER + "\n";

    private static String row(String model, String licence, String status, String aliases,
                              String reportedAs) {
        return String.join("\t", model, licence, status, aliases, reportedAs,
                "ROADMAP.md shortlist", "2026-08-29") + "\n";
    }

    private static final String VALID = HEAD
            + row("Qwen3-Embedding", "Apache-2.0", "ELIGIBLE", "Qwen3-Embedding-0.6B", "-")
            + row("SPLADE-Code", "CC-BY-NC-SA-4.0", "DISQUALIFIED", "splade-code-8B", "-")
            + row("C2LLM", "UNRESOLVED", "UNRESOLVED", "C2LLM-0.5B,C2LLM-7B", "open (HF)");

    // ---------------------------------------------------------------- the vocabulary (M2)

    @Test
    @DisplayName("SC-007: each of the six non-licence strings is rejected as NOT A LICENCE NAME")
    void sloganStringsAreRejected() {
        // The row's refusal names this exactly: "ranking C2LLM, or any model, on a licence string
        // that is not a licence name". These six are the strings that shape actually takes.
        for (String slogan : List.of("open (HF)", "open", "open weights", "permissive", "free", "HF")) {
            assertThatThrownBy(() -> ModelLicenceRegister.statusOf(slogan))
                    .as("\"%s\" must be rejected", slogan)
                    .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                    .hasMessageContaining("not a licence name")
                    .hasMessageContaining(slogan);
        }
    }

    @Test
    @DisplayName("SC-012: GPL-3.0 is a licence NAME that disqualifies — a different outcome entirely")
    void realLicenceNameOutsideTheCompatibleSetIsDisqualifiedNotUnrecognised() {
        // If these two collapsed into one failure, `open (HF)` and `CC-BY-NC-4.0` would produce the
        // same diagnostic and the distinction the row exists to draw would be invisible in the one
        // place it is enforced.
        assertThat(ModelLicenceRegister.statusOf("GPL-3.0"))
                .isEqualTo(ModelLicenceRegister.Status.DISQUALIFIED);
        assertThat(ModelLicenceRegister.statusOf("Apache-2.0"))
                .isEqualTo(ModelLicenceRegister.Status.ELIGIBLE);
        assertThat(ModelLicenceRegister.statusOf("MIT"))
                .isEqualTo(ModelLicenceRegister.Status.ELIGIBLE);
        assertThat(ModelLicenceRegister.statusOf("UNRESOLVED"))
                .isEqualTo(ModelLicenceRegister.Status.UNRESOLVED);
    }

    @Test
    @DisplayName("the three vocabulary sets are disjoint and the derivation is total over them")
    void vocabularyIsAPartition() {
        assertThat(ModelLicenceRegister.APACHE_COMPATIBLE)
                .doesNotContainAnyElementsOf(ModelLicenceRegister.KNOWN_INCOMPATIBLE);
        assertThat(ModelLicenceRegister.APACHE_COMPATIBLE)
                .doesNotContain(ModelLicenceRegister.UNRESOLVED);
        assertThat(ModelLicenceRegister.KNOWN_INCOMPATIBLE)
                .doesNotContain(ModelLicenceRegister.UNRESOLVED);
        for (String licence : ModelLicenceRegister.APACHE_COMPATIBLE) {
            assertThat(ModelLicenceRegister.statusOf(licence))
                    .isEqualTo(ModelLicenceRegister.Status.ELIGIBLE);
        }
        for (String licence : ModelLicenceRegister.KNOWN_INCOMPATIBLE) {
            assertThat(ModelLicenceRegister.statusOf(licence))
                    .isEqualTo(ModelLicenceRegister.Status.DISQUALIFIED);
        }
    }

    // ---------------------------------------------------------------- parsing (M1, M3, M4)

    @Test
    @DisplayName("the valid register parses to exactly its rows — the positive control")
    void validRegisterParses() {
        List<ModelLicenceRegister.Entry> entries = ModelLicenceRegister.parse(VALID);
        assertThat(entries).hasSize(3);
        ModelLicenceRegister.Entry c2llm = entries.get(2);
        assertThat(c2llm.model()).isEqualTo("C2LLM");
        assertThat(c2llm.status()).isEqualTo(ModelLicenceRegister.Status.UNRESOLVED);
        assertThat(c2llm.reportedAs()).isEqualTo("open (HF)");
        assertThat(c2llm.aliases()).containsExactly("C2LLM-0.5B", "C2LLM-7B");
    }

    @Test
    @DisplayName("M3: a hand-written status that disagrees with its licence fails, NAMING the model")
    void declaredStatusMustEqualDerivedStatus() {
        String lie = HEAD + row("SPLADE-Code", "CC-BY-NC-SA-4.0", "ELIGIBLE", "-", "-");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(lie))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("SPLADE-Code")
                .hasMessageContaining("declares status ELIGIBLE")
                .hasMessageContaining("derives DISQUALIFIED");
    }

    @Test
    @DisplayName("SC-013: reportedAs is checked in BOTH directions")
    void reportedAsIsRequiredExactlyOnUnresolvedRows() {
        // Direction 1: an UNRESOLVED row that has dropped its reported string. Normalising the
        // string away erases the only visible trace of the defect this feature records.
        String silent = HEAD + row("C2LLM", "UNRESOLVED", "UNRESOLVED", "-", "-");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(silent))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("C2LLM")
                .hasMessageContaining("if and only if");

        // Direction 2: a resolved row carrying one anyway. Without this the field becomes a free
        // comment column and stops meaning "this is why the row is unresolved".
        String noisy = HEAD + row("Qwen3-Embedding", "Apache-2.0", "ELIGIBLE", "-", "open (HF)");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(noisy))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("Qwen3-Embedding")
                .hasMessageContaining("ELIGIBLE");
    }

    @Test
    @DisplayName("SC-013: a duplicate key and a duplicate ALIAS both fail")
    void keysAndAliasesShareOneNamespace() {
        String dupKey = HEAD
                + row("C2LLM", "UNRESOLVED", "UNRESOLVED", "-", "open (HF)")
                + row("C2LLM", "Apache-2.0", "ELIGIBLE", "-", "-");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(dupKey))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("already claimed by C2LLM");

        // The alias case is the one that matters and the one a key-only check misses: a checkpoint
        // claimed by two families resolves to whichever row the reader happens to hit first.
        String dupAlias = HEAD
                + row("SPLADE-Code", "CC-BY-NC-SA-4.0", "DISQUALIFIED", "splade-v3", "-")
                + row("SPLADE-Open", "Apache-2.0", "ELIGIBLE", "splade-v3", "-");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(dupAlias))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("splade-v3")
                .hasMessageContaining("already claimed by SPLADE-Code");
    }

    @Test
    @DisplayName("a short row and an actually-empty field are parse failures, not blank rows")
    void malformedRowsFail() {
        String shortRow = HEAD + "C2LLM\tUNRESOLVED\tUNRESOLVED\n";
        assertThatThrownBy(() -> ModelLicenceRegister.parse(shortRow))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("expected 7 tab-separated fields, found 3");

        // "-" is the explicit empty marker precisely so a truncated line cannot read as an
        // intentionally blank one.
        String emptyField = HEAD + String.join("\t",
                "C2LLM", "UNRESOLVED", "UNRESOLVED", "", "open (HF)", "ROADMAP.md", "2026-08-29") + "\n";
        assertThatThrownBy(() -> ModelLicenceRegister.parse(emptyField))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("field 4 is empty");
    }

    @Test
    @DisplayName("a wrong or absent header fails, naming the expected shape")
    void headerIsExact() {
        assertThatThrownBy(() -> ModelLicenceRegister.parse("model\tlicence\tstatus\n"))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("header must be exactly");
        assertThatThrownBy(() -> ModelLicenceRegister.parse("# only a comment\n"))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("no header line");
    }

    // ---------------------------------------------------------------- the render (M5)

    @Test
    @DisplayName("the render is exact, and an UNRESOLVED row shows its reported string")
    void renderIsExact() {
        assertThat(ModelLicenceRegister.renderTable(ModelLicenceRegister.parse(VALID)))
                .isEqualTo("""
                        | model | licence | status | reported as |
                        |---|---|---|---|
                        | `Qwen3-Embedding` | `Apache-2.0` | ELIGIBLE | — |
                        | `SPLADE-Code` | `CC-BY-NC-SA-4.0` | DISQUALIFIED | — |
                        | `C2LLM` | `UNRESOLVED` | UNRESOLVED | `open (HF)` |
                        """);
    }

    // ---------------------------------------------------------------- the detector (M6, M7)

    @Test
    @DisplayName("FR-024b: review-context-llm-execution is the live near-miss and must NOT match")
    void theLiveNearMissDoesNotMatch() {
        // This row id contains the substring "llm" and is a context-assembly feature. It is the
        // reason the detector splits on '-' and compares whole segment runs instead of scanning for
        // substrings, and it is named here rather than left as one of 273 incidental passes —
        // because a case that only exists inside a live-board scan disappears when the board is
        // edited.
        List<ModelLicenceRegister.Entry> register = ModelLicenceRegister.parse(VALID);
        assertThat(ModelLicenceRegister.namesModel("review-context-llm-execution", register)).isEmpty();
        assertThat(ModelLicenceRegister.modelShapedTokens("review-context-llm-execution")).isEmpty();
    }

    @Test
    @DisplayName("SC-014: a ranked row naming an unresolved model is caught, by canonical name")
    void aRowIdNamingAnUnresolvedModelIsCaught() {
        List<ModelLicenceRegister.Entry> register = ModelLicenceRegister.parse(VALID);
        assertThat(ModelLicenceRegister.namesModel("c2llm-dense-seed-lane", register))
                .containsExactly("C2LLM");
        // An alias resolves to the family key, not to itself: the board must not be able to rank a
        // checkpoint by spelling it differently from the register.
        assertThat(ModelLicenceRegister.namesModel("splade-code-8b-sparse-lane", register))
                .containsExactly("SPLADE-Code");
    }

    @Test
    @DisplayName("SC-014: an UNREGISTERED model-shaped token is caught — the actual #226 failure")
    void anUnregisteredModelShapedTokenIsCaught() {
        // This is the case that matters most: a NEW model, ranked before anyone resolved its
        // licence. By definition it is not in the register, so namesModel cannot see it.
        assertThat(ModelLicenceRegister.modelShapedTokens("frobnicator-7b-lane"))
                .containsExactly("frobnicator-7b");
        assertThat(ModelLicenceRegister.modelShapedTokens("dense-seeds-via-gigamodel-0.5b"))
                .contains("gigamodel-0.5b");
    }

    @Test
    @DisplayName("an ELIGIBLE name is NOT cover for an unregistered model in the same row ID")
    void anEligibleNameDoesNotShieldAnUnregisteredShapedToken() {
        // The hole the diff gate found. M7 originally skipped the shape check whenever the row
        // named any registered model, so this id passed BOTH legs: M6 saw Qwen3-Embedding
        // (ELIGIBLE) and waved it through, and M7 never ran. It is the exact failure ROADMAP #226
        // was filed for, wearing an eligible model's name as cover.
        List<ModelLicenceRegister.Entry> register = ModelLicenceRegister.parse(VALID);
        String id = "qwen3-embedding-0.6b-frobnicator-7b-lane";

        assertThat(ModelLicenceRegister.namesModel(id, register))
                .as("M6 is satisfied: the row does name a registered, eligible model")
                .containsExactly("Qwen3-Embedding");
        assertThat(ModelLicenceRegister.unregisteredShapedTokens(id, register))
                .as("and M7 must still fire, because frobnicator-7b is accounted for by nothing")
                .contains("frobnicator-7b");
    }

    @Test
    @DisplayName("a registered checkpoint alias is NOT reported as an unregistered shaped token")
    void registeredCheckpointAliasesAreAccountedFor() {
        // The other direction of the same leg. Without it the fix above would fire on every row
        // that legitimately names a registered checkpoint, and a gate that cries wolf on correct
        // rows is a gate that gets switched off.
        List<ModelLicenceRegister.Entry> register = ModelLicenceRegister.parse(VALID);
        assertThat(ModelLicenceRegister.modelShapedTokens("qwen3-embedding-0.6b-lane"))
                .as("the token IS model-shaped")
                .contains("qwen3-embedding-0.6b");
        assertThat(ModelLicenceRegister.unregisteredShapedTokens("qwen3-embedding-0.6b-lane", register))
                .as("but it is a registered alias, so nothing is unaccounted for")
                .isEmpty();
    }

    @Test
    @DisplayName("US3.1: a slogan in a TSV row fails naming BOTH the model and the string")
    void anInvalidLicenceInARowNamesTheModel() {
        // statusOf is a pure function of one string and cannot know whose row it is. The spec's
        // contract is that the failure names both; the diff gate found that only the string was
        // named once the value arrived through parse().
        String slogan = HEAD + row("C2LLM", "open (HF)", "UNRESOLVED", "-", "open (HF)");
        assertThatThrownBy(() -> ModelLicenceRegister.parse(slogan))
                .isInstanceOf(ModelLicenceRegister.RegisterError.class)
                .hasMessageContaining("C2LLM")
                .hasMessageContaining("not a licence name")
                .hasMessageContaining("open (HF)");
    }

    @Test
    @DisplayName("the shaped-token rule does not fire on version strings, sizes or bare quantities")
    void shapedTokenRuleHasNoObviousFalsePositives() {
        // Each of these appears in roadmap prose. If the detector fired on them it would be a
        // nuisance, and a gate that fires on 10.4.0 is a gate that gets switched off.
        for (String id : List.of("apache2-licence-posture", "gate-b-k-sweep", "lucene-10.4.0-bump",
                "index-heap-floor-6g", "moat-roster-floor-pinned-capacity",
                "graph-expansion-latency")) {
            assertThat(ModelLicenceRegister.modelShapedTokens(id))
                    .as("%s must not read as a model", id)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("the shape rule catches only SOME models — measured against the register itself")
    void theShapeRuleIsPartialAndTheGapIsMeasured() {
        // FR-024a's first draft justified the pattern as "how every model on the shortlist is
        // written". The final review measured it and the claim was false. This test is what stops
        // the claim coming back: it asserts the gap rather than describing it.
        List<ModelLicenceRegister.Entry> register = ModelLicenceRegister.parse(VALID);

        // A family key with no parameter count is invisible to the shape rule.
        assertThat(ModelLicenceRegister.modelShapedTokens("voyage-code-3-rerank-lane"))
                .as("no parameter count, so nothing is model-shaped here")
                .isEmpty();
        assertThat(ModelLicenceRegister.modelShapedTokens("codesage-large-seed-lane"))
                .as("a plausible FUTURE model with no size suffix passes the shape rule entirely; "
                        + "only registration catches it, and registration is a human act")
                .isEmpty();

        // Which is exactly why the NAME check has to exist too: a registered no-size family is
        // still caught, by name.
        List<ModelLicenceRegister.Entry> withVoyage = ModelLicenceRegister.parse(
                HEAD + row("Voyage-code-3", "PROPRIETARY", "DISQUALIFIED", "-", "-"));
        assertThat(ModelLicenceRegister.namesModel("voyage-code-3-rerank-lane", withVoyage))
                .containsExactly("Voyage-code-3");
        assertThat(ModelLicenceRegister.namesModel("codesage-large-seed-lane", register))
                .as("and an unregistered no-size model is caught by NEITHER leg — which is the "
                        + "gap, stated as an assertion rather than as prose")
                .isEmpty();
    }

    @Test
    @DisplayName("`m` is a live false-positive unit, and the behaviour is pinned rather than denied")
    void megabyteQuantitiesAreAKnownFalsePositiveShape() {
        // The published rationale names heap sizes (6g) as excluded — and `g` IS excluded. `m` is
        // not, and the board discusses megabyte quantities. No such row id exists today; if one is
        // written the remedy is to rename the row, not to weaken the rule. Pinned so the behaviour
        // is a decision rather than a surprise.
        assertThat(ModelLicenceRegister.modelShapedTokens("index-heap-6g-floor"))
                .as("`g` is not a parameter-count suffix and must never match")
                .isEmpty();
        assertThat(ModelLicenceRegister.modelShapedTokens("index-heap-512m-floor"))
                .as("`m` does match, because 137M-class models are written that way. This is the "
                        + "known false-positive shape, and the remedy is a row rename.")
                .contains("heap-512m");
    }

    @Test
    @DisplayName("the shaped-token run is capped at three segments, and OVERLAPPING runs all report")
    void shapedTokenRunIsBoundedAndOverlapsAreReported() {
        // Written after the first version of this test failed. It asserted containsExactly(
        // "frobnicator-7b") and got ["c-frobnicator-7b", "frobnicator-7b"], because a 3-segment run
        // ending in the same size token also matches. The rule was right and the expectation was
        // wrong, so the expectation moved.
        //
        // The honest statement of what this detector does: it decides WHETHER a row id carries a
        // model-shaped token, and reports every run that matched. It does NOT claim to name the
        // model exactly — neither the shortest nor the longest run is reliably the real name
        // ("embedding-0.6b" is the shortest match inside "qwen3-embedding-0.6b", and it is the
        // worse name). Detection is the contract; naming is a convenience the diagnostic offers.
        assertThat(ModelLicenceRegister.modelShapedTokens("a-b-c-frobnicator-7b"))
                .as("exactly the runs of <= 3 segments; the 4- and 5-segment runs that also end in "
                        + "'7b' are excluded, which is the cap doing its work")
                .containsExactlyInAnyOrder("c-frobnicator-7b", "frobnicator-7b");
    }
}
