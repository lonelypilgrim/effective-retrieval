package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 311 — {@code contracts/tie-break-rule.md} T1–T8, asserted for EVERY registered rule.
 *
 * <p>Parameterized over {@link TieBreakRules#all()} rather than over a hand-written list, so a rule
 * added later cannot silently violate the contract (spec TQ-007). {@link #shippedSetIsNotVacuous()}
 * is what stops that parameterization from being a lie: a parameterized test over an empty source
 * reports success having asserted nothing, which would discharge TQ-007 with no coverage at all.
 */
class TieBreakRuleContractTest {

    /** Deterministic: a seeded generator, so a failure is reproducible from the report alone. */
    private static final long SEED = 311_311L;

    private static final int POPULATION = 1_000;

    static List<TieBreakRule> rules() {
        return TieBreakRules.all();
    }

    // ---------------------------------------------------------------- the anti-vacuity guard (T005a)

    @Test
    @DisplayName("the shipped rule set is non-empty and is exactly the two pinned names")
    void shippedSetIsNotVacuous() {
        List<TieBreakRule> all = TieBreakRules.all();

        assertThat(all).hasSize(2);
        assertThat(all.stream().map(TieBreakRule::name).collect(Collectors.toSet()))
                .isEqualTo(Set.of("alphabetical", "subject-coupling"));
        assertThat(TieBreakRules.DEFAULT_NAME).isEqualTo("subject-coupling");
    }

    // ------------------------------------------------------------------------------- T1: totality

    @ParameterizedTest(name = "T1 totality — {0}")
    @MethodSource("rules")
    void comparesZeroOnlyForEqualArtifactIds(TieBreakRule rule) {
        List<TieBreakCandidate> population = population();

        for (int i = 0; i < population.size(); i++) {
            for (int j = i + 1; j < population.size(); j++) {
                TieBreakCandidate a = population.get(i);
                TieBreakCandidate b = population.get(j);
                boolean sameId = a.artifactId().equals(b.artifactId());
                assertThat(rule.compare(a, b) == 0)
                        .as("compare==0 iff same artifactId: %s vs %s", a.artifactId(), b.artifactId())
                        .isEqualTo(sameId);
            }
        }
        // and reflexively zero against itself
        assertThat(rule.compare(population.get(0), population.get(0))).isZero();
    }

    // ------------------------------------------------------- T2: antisymmetry and transitivity

    @ParameterizedTest(name = "T2 antisymmetry — {0}")
    @MethodSource("rules")
    void isAntisymmetric(TieBreakRule rule) {
        List<TieBreakCandidate> population = population();

        for (int i = 0; i < population.size(); i++) {
            for (int j = i + 1; j < population.size(); j++) {
                int forward = Integer.signum(rule.compare(population.get(i), population.get(j)));
                int backward = Integer.signum(rule.compare(population.get(j), population.get(i)));
                assertThat(forward).isEqualTo(-backward);
            }
        }
    }

    @ParameterizedTest(name = "T2 transitivity — {0}")
    @MethodSource("rules")
    void isTransitive(TieBreakRule rule) {
        List<TieBreakCandidate> population = new ArrayList<>(population().subList(0, 120));
        population.sort(rule.comparator());

        // A sorted list under a transitive total order is pairwise ordered at every distance.
        for (int i = 0; i < population.size(); i++) {
            for (int j = i + 1; j < population.size(); j++) {
                assertThat(rule.compare(population.get(i), population.get(j)))
                        .as("sorted position %d must precede %d", i, j)
                        .isNegative();
            }
        }
    }

    // ------------------------------------------------------------------------- T3: score dominates

    @ParameterizedTest(name = "T3 score dominates — {0}")
    @MethodSource("rules")
    void higherScoreAlwaysWins(TieBreakRule rule) {
        // Deliberately stacked AGAINST the higher-scoring row on every later component: it sorts last
        // alphabetically AND has the lowest possible coupling. Score must still win.
        TieBreakCandidate high = candidate("zzz.Last", 0.90, 1);
        TieBreakCandidate low = candidate("aaa.First", 0.55, 99);

        assertThat(rule.compare(high, low)).isNegative();
        assertThat(rule.compare(low, high)).isPositive();
    }

    // ------------------------------------------------------------------------ T4: identifier last

    @ParameterizedTest(name = "T4 identifier last — {0}")
    @MethodSource("rules")
    void identifierBreaksTheFinalTie(TieBreakRule rule) {
        TieBreakCandidate a = candidate("aaa.Alpha", 1.0, 7);
        TieBreakCandidate b = candidate("bbb.Beta", 1.0, 7);

        assertThat(rule.compare(a, b)).isNegative();
        assertThat(rule.compare(b, a)).isPositive();
    }

    // ------------------------------------------------------------- T5: permutation invariance

    @ParameterizedTest(name = "T5 permutation invariance — {0}")
    @MethodSource("rules")
    void sortingAShuffledInputYieldsTheSameOutput(TieBreakRule rule) {
        List<TieBreakCandidate> first = new ArrayList<>(population());
        first.sort(rule.comparator());
        List<String> expected = ids(first);

        Random shuffler = new Random(SEED + 1);
        for (int round = 0; round < 5; round++) {
            List<TieBreakCandidate> shuffled = new ArrayList<>(population());
            Collections.shuffle(shuffled, shuffler);
            shuffled.sort(rule.comparator());
            assertThat(ids(shuffled)).as("shuffle round %d", round).isEqualTo(expected);
        }
    }

    // ------------------------------------------------------------------------------ T6: purity

    @ParameterizedTest(name = "T6 purity — {0}")
    @MethodSource("rules")
    void repeatedComparisonsAreStable(TieBreakRule rule) {
        TieBreakCandidate a = candidate("org.A", 1.0, 3);
        TieBreakCandidate b = candidate("org.B", 1.0, 5);

        int first = rule.compare(a, b);
        for (int i = 0; i < 50; i++) {
            assertThat(rule.compare(a, b)).isEqualTo(first);
        }
    }

    // -------------------------------------------------------------------------- T7: name stability

    @ParameterizedTest(name = "T7 name stability — {0}")
    @MethodSource("rules")
    void nameIsStableAndMatchesTheRegistryKey(TieBreakRule rule) {
        String name = rule.name();

        assertThat(name).isNotBlank();
        assertThat(rule.name()).isEqualTo(name);
        assertThat(TieBreakRules.resolve(name)).isSameAs(rule);
    }

    // ----------------------------------------------------------------------- T8: score untouched

    @ParameterizedTest(name = "T8 score untouched — {0}")
    @MethodSource("rules")
    void comparingDoesNotMutateCandidates(TieBreakRule rule) {
        TieBreakCandidate a = candidate("org.A", 0.75, 4);
        TieBreakCandidate b = candidate("org.B", 0.75, 9);

        rule.compare(a, b);
        rule.compare(b, a);

        assertThat(a.score()).isEqualTo(0.75);
        assertThat(a.couplingDegree()).isEqualTo(4);
        assertThat(b.score()).isEqualTo(0.75);
        assertThat(b.couplingDegree()).isEqualTo(9);
    }

    // ------------------------------------------------------------------- the degeneracy property

    @Test
    @DisplayName("with every coupling degree 1 and no declared candidate, subject-coupling reproduces alphabetical"
            + " exactly")
    void degeneratesToAlphabeticalWhenNoCandidateIsMoreCoupled() {
        // The common case for a lexical (non-subject) seed. There is deliberately no branch
        // implementing this in SubjectCouplingTieBreak — it falls out of the comparator chain, which
        // is why it is asserted here rather than written as a code path.
        List<TieBreakCandidate> flat = new ArrayList<>();
        Random random = new Random(SEED + 2);
        for (int i = 0; i < 200; i++) {
            flat.add(candidate("org.pkg.Type" + String.format("%04d", random.nextInt(100_000)),
                    random.nextInt(3) == 0 ? 1.0 : 0.55, 1));
        }

        List<TieBreakCandidate> byCoupling = new ArrayList<>(flat);
        byCoupling.sort(new SubjectCouplingTieBreak().comparator());
        List<TieBreakCandidate> byAlpha = new ArrayList<>(flat);
        byAlpha.sort(new AlphabeticalTieBreak().comparator());

        assertThat(ids(byCoupling)).isEqualTo(ids(byAlpha));
    }

    @Test
    @DisplayName("with degrees varying, the two rules disagree — the degeneracy test is not vacuous")
    void theTwoRulesActuallyDifferWhenCouplingVaries() {
        // Guards the test above: if subject-coupling never differed from alphabetical on ANY input,
        // `degeneratesToAlphabeticalWhenNoCandidateIsMoreCoupled` would pass for the wrong reason.
        List<TieBreakCandidate> mixed = List.of(
                candidate("aaa.Weak", 1.0, 1),
                candidate("zzz.Strong", 1.0, 6));

        List<TieBreakCandidate> byCoupling = new ArrayList<>(mixed);
        byCoupling.sort(new SubjectCouplingTieBreak().comparator());
        List<TieBreakCandidate> byAlpha = new ArrayList<>(mixed);
        byAlpha.sort(new AlphabeticalTieBreak().comparator());

        assertThat(ids(byCoupling)).containsExactly("zzz.Strong", "aaa.Weak");
        assertThat(ids(byAlpha)).containsExactly("aaa.Weak", "zzz.Strong");
    }

    // ------------------------------------------------ feature 528: the declared-follow step (FR-001, FR-003)

    @Test
    @DisplayName("subject-coupling: a declared follow wins a full tie, and only a full tie")
    void declaredFollowDecidesOnlyAFullTie() {
        SubjectCouplingTieBreak rule = new SubjectCouplingTieBreak();

        // Score decides first: a declared follow with a lower score still ranks second.
        TieBreakCandidate declaredLow = declared("zzz.Entry", 0.85, 1);
        TieBreakCandidate undeclaredHigh = candidate("aaa.Caller", 1.0, 1);
        // Coupling decides second: a more-coupled undeclared row ranks ahead of a declared follow.
        TieBreakCandidate declaredWeak = declared("aaa.Entry", 1.0, 1);
        TieBreakCandidate undeclaredStrong = candidate("zzz.Caller", 1.0, 2);
        // A full tie: the declared follow ranks ahead although its id sorts last.
        TieBreakCandidate declaredLast = declared("zzz.Entry", 1.0, 1);
        TieBreakCandidate undeclaredFirst = candidate("aaa.Caller", 1.0, 1);
        // Two declared follows at a full tie: the id decides, ascending.
        TieBreakCandidate declaredA = declared("aaa.Entry", 1.0, 1);
        TieBreakCandidate declaredB = declared("bbb.Entry", 1.0, 1);

        assertThat(rule.compare(undeclaredHigh, declaredLow)).isNegative();
        assertThat(rule.compare(undeclaredStrong, declaredWeak)).isNegative();
        assertThat(rule.compare(declaredLast, undeclaredFirst)).isNegative();
        assertThat(rule.compare(undeclaredFirst, declaredLast)).isPositive();
        assertThat(rule.compare(declaredA, declaredB)).isNegative();
        assertThat(rule.compare(declaredB, declaredA)).isPositive();
    }

    @Test
    @DisplayName("alphabetical ignores the declared follow: id ascending at an equal score")
    void alphabeticalIgnoresTheDeclaredFollow() {
        AlphabeticalTieBreak rule = new AlphabeticalTieBreak();
        TieBreakCandidate declaredLast = declared("zzz.Entry", 1.0, 1);
        TieBreakCandidate undeclaredFirst = candidate("aaa.Caller", 1.0, 1);

        assertThat(rule.compare(undeclaredFirst, declaredLast)).isNegative();
        assertThat(rule.compare(declaredLast, undeclaredFirst)).isPositive();
    }

    @Test
    @DisplayName("a candidate written against the three pre-528 accessors is not a declared follow")
    void aCandidateWithoutTheDeclaredAccessorDefaultsToUndeclared() {
        // FR-005: an externally registered rule or candidate that predates 528 compiles and orders as before.
        TieBreakCandidate legacy = new TieBreakCandidate() {
            @Override
            public double score() {
                return 1.0;
            }

            @Override
            public int couplingDegree() {
                return 1;
            }

            @Override
            public String artifactId() {
                return "zzz.Legacy";
            }
        };
        TieBreakCandidate undeclaredFirst = candidate("aaa.Caller", 1.0, 1);

        assertThat(legacy.declaredFollow()).isFalse();
        assertThat(new SubjectCouplingTieBreak().compare(undeclaredFirst, legacy)).isNegative();
    }

    // ------------------------------------------------------------------------------------ helpers

    private static List<TieBreakCandidate> population() {
        Random random = new Random(SEED);
        List<TieBreakCandidate> candidates = new ArrayList<>(POPULATION);
        for (int i = 0; i < POPULATION; i++) {
            // Distinct ids by construction (the index is part of the id), varied scores drawn from a
            // small set so plateaus are common, and coupling degrees 1..8.
            double score = switch (random.nextInt(4)) {
                case 0 -> 1.0;
                case 1 -> 0.8;
                case 2 -> 0.55;
                default -> 1.0; // plateaus are the case this feature exists for — over-represent them
            };
            // Feature 528: about a third are declared follows, so every property above also holds across the
            // declared-follow step.
            candidates.add(new StubCandidate("org.pkg.C" + String.format("%05d", i), score, 1 + random.nextInt(8),
                    random.nextInt(3) == 0));
        }
        return candidates;
    }

    private static List<String> ids(List<TieBreakCandidate> candidates) {
        return candidates.stream().map(TieBreakCandidate::artifactId).toList();
    }

    private static TieBreakCandidate candidate(String id, double score, int couplingDegree) {
        return new StubCandidate(id, score, couplingDegree, false);
    }

    private static TieBreakCandidate declared(String id, double score, int couplingDegree) {
        return new StubCandidate(id, score, couplingDegree, true);
    }

    /**
     * A plain stub — no graph fixture, which is the whole point of the narrow view interface. Feature 528: the record's
     * {@code declaredFollow} accessor implements {@code TieBreakCandidate.declaredFollow()}.
     */
    private record StubCandidate(String artifactId, double score, int couplingDegree, boolean declaredFollow)
            implements TieBreakCandidate {
    }
}
