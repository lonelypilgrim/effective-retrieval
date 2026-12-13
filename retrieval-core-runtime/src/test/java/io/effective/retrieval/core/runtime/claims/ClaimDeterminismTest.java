package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T022 / FR-025): the same snapshot, claims and bounds produce byte-identical output —
 * including across shuffled link insertion order, which is the 173 hash-seed lesson applied here.
 */
class ClaimDeterminismTest {

    private final CheckFactsService service = new CheckFactsService();

    private List<Artifact> artifacts() {
        return List.of(
                artifact("java.method:a", "java.method", "a", "app.A#a()"),
                artifact("java.method:b", "java.method", "b", "app.B#b()"),
                artifact("java.method:dup", "java.method", "shared", "app.C#shared()"),
                artifact("java.method:dup2", "java.method", "shared", "app.D#shared()"),
                artifact("db.table:t", "db.table", "t", "public.t"));
    }

    private List<Link> linkSet() {
        return new ArrayList<>(List.of(
                link("java.method:a", "java.method:b", "calls"),
                link("java.method:b", "db.table:t", "writes"),
                link("java.method:dup", "java.method:b", "calls"),
                link("java.method:dup2", "db.table:t", "writes")));
    }

    private List<FactClaim> claims() {
        return List.of(
                reaches("a", "a", null, null),
                reaches("shared", "t", null, null),
                hasKind("shared", "java.method"),
                links("shared", "calls", "b"),
                links("shared", "writes", "t"),
                reaches("a", "t", null, null),
                links("a", "writes", "t"));
    }

    private String render(ClaimBatchResult r) {
        StringBuilder sb = new StringBuilder();
        r.results().forEach(x -> sb.append(x.verdict().token()).append('|')
                .append(x.posture() == null ? "-" : x.posture().token()).append('|')
                .append(x.witnesses()).append('|')
                .append(x.subject().resolvedId()).append('|')
                .append(x.subject().candidatesTotal()).append('|')
                .append(x.reason()).append('|')
                // Feature 496 (T009, FR-002): the witness path is part of the answer; this fixture's paths are unique
                // shortest paths, so insertion order must not reach them either.
                .append(x.witnessPath()).append('|')
                .append(x.candidates()).append('\n'));
        sb.append(r.rollup());
        return sb.toString();
    }

    @Test
    void repeatedRunsOverTheSameSnapshotAreByteIdentical() {
        GraphSnapshot g = graph(artifacts(), linkSet());
        String first = render(service.check(g, registry(), null, claims(), "FRESH", "g1"));
        for (int i = 0; i < 3; i++) {
            assertThat(render(service.check(g, registry(), null, claims(), "FRESH", "g1")))
                    .isEqualTo(first);
        }
    }

    @Test
    void shuffledLinkInsertionOrderProducesTheSameOutput() {
        String expected = render(service.check(graph(artifacts(), linkSet()), registry(), null,
                claims(), "FRESH", "g1"));
        for (long seed : new long[]{1L, 7L, 42L, 1234L}) {
            List<Link> shuffled = linkSet();
            Collections.shuffle(shuffled, new java.util.Random(seed));
            assertThat(render(service.check(graph(artifacts(), shuffled), registry(), null,
                    claims(), "FRESH", "g1")))
                    .describedAs("insertion order must not reach the answer (seed %d)", seed)
                    .isEqualTo(expected);
        }
    }
}
