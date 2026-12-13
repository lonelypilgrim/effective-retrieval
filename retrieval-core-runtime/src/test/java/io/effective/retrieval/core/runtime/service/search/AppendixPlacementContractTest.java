package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.appendix;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.contiguous;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.graphRowWithProvenance;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.lexical;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ranks;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 310 (T004, T010) — the contract EVERY placement strategy must satisfy, run against every
 * strategy the registry ships (contracts/placement-strategy.md P1-P6).
 *
 * <p>Parameterized rather than duplicated per strategy on purpose: a new strategy inherits this
 * whole suite by being registered, which is what makes FR-016b's "implement the strategy alone"
 * true rather than aspirational.
 */
class AppendixPlacementContractTest {

    private static Stream<AppendixPlacementStrategy> strategies() {
        return AppendixPlacements.all().stream();
    }

    // ---------------------------------------------------------------- P1: permutation

    @ParameterizedTest
    @MethodSource("strategies")
    void placementIsAPermutation_noRowAddedDroppedOrDuplicated(AppendixPlacementStrategy strategy) {
        List<RankedResult> lexicalRows = lexical(173);
        List<RankedResult> appendixRows = appendix(25, 173);

        List<RankedResult> placed = strategy.place(lexicalRows, appendixRows, 20);

        assertThat(placed).hasSize(198);
        assertThat(ids(placed)).containsExactlyInAnyOrderElementsOf(
                Stream.concat(ids(lexicalRows).stream(), ids(appendixRows).stream()).toList());
    }

    // ---------------------------------------------------------------- P2: row identity

    @ParameterizedTest
    @MethodSource("strategies")
    void onlyRankDiffers_everyOtherFieldIsCarriedThrough(AppendixPlacementStrategy strategy) {
        RankedResult source = graphRowWithProvenance("A1", 174);

        List<RankedResult> placed = strategy.place(lexical(3), List.of(source), 20);

        RankedResult served = placed.stream()
                .filter(row -> row.artifactId().equals("A1")).findFirst().orElseThrow();
        assertThat(served.matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(served.score()).isEqualTo(0.85);
        assertThat(served.confidence()).isEqualTo(source.confidence());
        assertThat(served.explanation()).isEqualTo("reverse calls edge (EXACT) from seed PatientService");
        assertThat(served.sourceLocation()).isEqualTo("src/main/java/org/example/A1.java:42");
        assertThat(served.evidenceAvailable()).isTrue();
        assertThat(served.qualifiedName()).isEqualTo("org.example.A1");
        assertThat(served.kind()).isEqualTo("java.class");
        assertThat(served.module()).isEqualTo("api");
        assertThat(served.role()).isEqualTo("service");
        assertThat(served.matchedTokens()).containsExactly("callers");
    }

    // ---------------------------------------------------------------- P3: rank contiguity

    @ParameterizedTest
    @MethodSource("strategies")
    void ranksAreContiguousFromOne(AppendixPlacementStrategy strategy) {
        List<RankedResult> placed = strategy.place(lexical(17), appendix(6, 17), 20);

        assertThat(ranks(placed)).isEqualTo(contiguous(23));
    }

    // ---------------------------------------------------------------- P4: determinism

    @ParameterizedTest
    @MethodSource("strategies")
    void repeatedCallsProduceIdenticalOrder(AppendixPlacementStrategy strategy) {
        List<RankedResult> lexicalRows = lexical(30);
        List<RankedResult> appendixRows = appendix(12, 30);

        List<String> first = ids(strategy.place(lexicalRows, appendixRows, 20));
        List<String> second = ids(strategy.place(lexicalRows, appendixRows, 20));

        assertThat(second).isEqualTo(first);
    }

    // ---------------------------------------------------------------- P5: intra-block order

    @ParameterizedTest
    @MethodSource("strategies")
    void relativeOrderWithinEachBlockIsNeverChanged(AppendixPlacementStrategy strategy) {
        List<RankedResult> placed = strategy.place(lexical(30), appendix(12, 30), 20);

        List<String> servedLexical = ids(placed).stream().filter(id -> id.startsWith("L")).toList();
        List<String> servedAppendix = ids(placed).stream().filter(id -> id.startsWith("A")).toList();
        assertThat(servedLexical).isEqualTo(ids(lexical(30)));
        assertThat(servedAppendix).isEqualTo(ids(appendix(12, 30)));
    }

    // ---------------------------------------------------------------- P6: degenerate inputs

    @ParameterizedTest
    @MethodSource("strategies")
    void emptyAppendixServesLexicalUnchanged(AppendixPlacementStrategy strategy) {
        List<RankedResult> placed = strategy.place(lexical(40), List.of(), 20);

        assertThat(ids(placed)).isEqualTo(ids(lexical(40)));
        assertThat(ranks(placed)).isEqualTo(contiguous(40));
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void emptyLexicalServesAppendixStartingAtRankOne(AppendixPlacementStrategy strategy) {
        List<RankedResult> placed = strategy.place(List.of(), appendix(6, 0), 20);

        assertThat(ids(placed)).containsExactly("A1", "A2", "A3", "A4", "A5", "A6");
        assertThat(ranks(placed)).isEqualTo(contiguous(6));
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void bothEmptyYieldsEmpty(AppendixPlacementStrategy strategy) {
        assertThat(strategy.place(List.of(), List.of(), 20)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("strategies")
    void nullInputsAreTreatedAsEmptyRatherThanThrowing(AppendixPlacementStrategy strategy) {
        assertThat(ids(strategy.place(null, appendix(3, 0), 20))).containsExactly("A1", "A2", "A3");
        assertThat(ids(strategy.place(lexical(3), null, 20))).containsExactly("L1", "L2", "L3");
        assertThat(strategy.place(null, null, 20)).isEmpty();
    }

    // ---------------------------------------------------------------- registry coverage

    @Test
    void bothShippedStrategiesAreRegisteredUnderTheirContractNames() {
        assertThat(AppendixPlacements.all().stream().map(AppendixPlacementStrategy::name))
                .containsExactlyInAnyOrder("reserved-budget", "trailing");
    }
}
