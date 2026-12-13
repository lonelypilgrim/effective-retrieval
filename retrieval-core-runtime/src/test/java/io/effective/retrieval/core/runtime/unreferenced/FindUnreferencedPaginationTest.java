package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (US4, FR-008/FR-009/FR-011, T2) — deterministic pagination: the cursor walk is
 * disjoint + exhaustive + duplicate-free in ascending id order; {@code totalMatched} is byte-stable
 * across ALL pages of one generation (locks the recompute-per-page choice as observable); the last
 * page has no cursor; the omitted count is the lossless remainder.
 */
class FindUnreferencedPaginationTest {

    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    private static GraphSnapshot fixture(int isolatedCount) {
        UnreferencedFixtures.Builder builder = UnreferencedFixtures.builder();
        for (int i = 0; i < isolatedCount; i++) {
            String id = String.format("java.method:com.example.Iso%03d#m()", i);
            builder.add(id, "java.method", "iso" + i);
        }
        // Adversarial insertion order: the page order must come from the SORT, not the builder.
        return builder.shuffle(42L).buildNoUnboundedScan();
    }

    private FindUnreferencedResult page(GraphSnapshot snapshot, String limit, String cursor) {
        return model.find(snapshot, new FindUnreferencedRequest("no_incoming", null, null, null, null,
                limit, cursor, null), UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(),
                "FRESH", EntrypointKindRegistry.empty());
    }

    @Test
    void cursorWalkVisitsEveryMatchExactlyOnceInAscendingIdOrder() {
        GraphSnapshot snapshot = fixture(23);
        Set<String> seen = new LinkedHashSet<>();
        List<Integer> totals = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            FindUnreferencedResult result = page(snapshot, "5", cursor);
            assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
            totals.add(result.totalMatched());
            List<String> ids = result.entries().stream()
                    .map(FindUnreferencedResult.Entry::artifactId).toList();
            assertThat(ids).isSorted();
            for (String id : ids) {
                assertThat(seen.add(id)).as("duplicate id %s", id).isTrue(); // disjoint pages.
            }
            cursor = result.nextCursor();
            pages++;
        } while (cursor != null);

        assertThat(seen).hasSize(23); // exhaustive — no gaps.
        assertThat(pages).isEqualTo(5); // 5+5+5+5+3.
        assertThat(new ArrayList<>(seen)).isSorted(); // globally ascending across the walk.
        // T2: totalMatched is stable across ALL pages of one generation (recompute-per-page locked).
        assertThat(totals).containsOnly(23);
    }

    @Test
    void omittedCountIsTheLosslessRemainderAfterEachPage() {
        GraphSnapshot snapshot = fixture(12);

        FindUnreferencedResult first = page(snapshot, "5", null);
        assertThat(first.entries()).hasSize(5);
        assertThat(first.omittedCount()).isEqualTo(7); // 12 - 5 remaining via the cursor.
        assertThat(first.nextCursor()).isNotBlank();

        FindUnreferencedResult second = page(snapshot, "5", first.nextCursor());
        assertThat(second.omittedCount()).isEqualTo(2);

        FindUnreferencedResult last = page(snapshot, "5", second.nextCursor());
        assertThat(last.entries()).hasSize(2);
        assertThat(last.omittedCount()).isZero();
        assertThat(last.nextCursor()).isNull(); // the final page carries no cursor.
    }

    @Test
    void singlePageResultHasNoCursorAndNoOmissions() {
        FindUnreferencedResult result = page(fixture(3), null, null);

        assertThat(result.entries()).hasSize(3);
        assertThat(result.totalMatched()).isEqualTo(3);
        assertThat(result.omittedCount()).isZero();
        assertThat(result.nextCursor()).isNull();
    }

    @Test
    void identicalCallsOnTheSameGenerationAreEqual() {
        GraphSnapshot snapshot = fixture(9);
        FindUnreferencedResult first = page(snapshot, "4", null);
        FindUnreferencedResult second = page(snapshot, "4", null);

        assertThat(second).isEqualTo(first);
        // And the minted cursors are byte-identical (deterministic codec, no randomness).
        assertThat(second.nextCursor()).isEqualTo(first.nextCursor());
    }

    @Test
    void staleCursorIsHardRejectedEndToEndAfterAGenerationChange() {
        // Mint under generation A, rebuild the SAME logical corpus as generation B, replay: the walk
        // is rejected with the stale code and NO partial results (ADJ-1, production-reachable path).
        GraphSnapshot generationA = fixture(8);
        FindUnreferencedResult first = page(generationA, "3", null);
        String mintedUnderA = first.nextCursor();
        assertThat(mintedUnderA).isNotBlank();

        UnreferencedFixtures.Builder rebuilt = UnreferencedFixtures.builder()
                .generation("art-gen-2", "graph-gen-2");
        for (int i = 0; i < 8; i++) {
            rebuilt.add(String.format("java.method:com.example.Iso%03d#m()", i), "java.method", "iso" + i);
        }
        GraphSnapshot generationB = rebuilt.buildNoUnboundedScan();

        FindUnreferencedResult replayed = page(generationB, "3", mintedUnderA);

        assertThat(replayed.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
        assertThat(replayed.entries()).isEmpty();
        assertThat(replayed.totalMatched()).isZero();
        assertThat(replayed.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.STALE_CURSOR);
            assertThat(d.recommendedAction()).contains("without a cursor");
        });
    }

    @Test
    void cursorInvalidatesWhenEitherGenerationMoves() {
        // The 179 dual-generation lesson: artifact gen unchanged but graph gen moved → still stale.
        GraphSnapshot generationA = fixture(6);
        String minted = page(generationA, "2", null).nextCursor();

        UnreferencedFixtures.Builder rebuilt = UnreferencedFixtures.builder()
                .generation(UnreferencedFixtures.GEN, "graph-gen-MOVED");
        for (int i = 0; i < 6; i++) {
            rebuilt.add(String.format("java.method:com.example.Iso%03d#m()", i), "java.method", "iso" + i);
        }

        FindUnreferencedResult replayed = page(rebuilt.buildNoUnboundedScan(), "2", minted);

        assertThat(replayed.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
        assertThat(replayed.diagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.STALE_CURSOR));
    }

    @Test
    void malformedCursorIsRejectedWithTheDistinctInvalidCursorCode() {
        FindUnreferencedResult result = page(fixture(4), "2", "not-a-cursor-%%%");

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_INVALID);
        assertThat(result.entries()).isEmpty();
        assertThat(result.diagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.INVALID_CURSOR));
    }
}
