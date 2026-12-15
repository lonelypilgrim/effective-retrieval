package io.effective.retrieval.core.runtime.impact.multi;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SeedRange;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ImpactFingerprintTest {
    private static String key(List<String> ids, String generation, String graph, String epoch,
            DiffSeedRequest diff, DiffSummary summary, Map<String, List<SeedRange>> ranges) {
        return ImpactFingerprint.of(Path.of("project"), generation, graph, epoch,
                ids, RetrievalControls.defaults(), 99, Set.of("kind"), diff, summary, ranges);
    }

    private static String explicit(List<String> ids) {
        return key(ids, "gen", "graph", null, null, null, Map.of());
    }

    @Test void domainAndByteFramingSeparateDelimitersAndNulls() {
        var ids = List.of("x", "y");
        assertThat(explicit(ids)).matches("[0-9a-f]{64}");
        assertThat(explicit(ids)).isEqualTo(explicit(List.of("y", "x", "y")));
        assertThat(explicit(ids)).isNotEqualTo(explicit(List.of("x\ny")));
        assertThat(explicit(List.of("x|a", "b"))).isNotEqualTo(explicit(List.of("x", "a|b")));
        assertThat(explicit(List.of("位置🙂", "b"))).isNotEqualTo(explicit(List.of("位置", "🙂b")));
        for (String other : List.of(
                key(ids, "gen-2", "graph", null, null, null, Map.of()),
                key(ids, "gen", "graph2", null, null, null, Map.of()),
                key(ids, "gen", "graph", "", null, null, Map.of()),
                key(ids, "gen", "graph", "null", null, null, Map.of()))) {
            assertThat(other).isNotEqualTo(explicit(ids));
        }
    }

    private static String diff(String commit, List<String> paths, List<SeedRange> ranges) {
        return key(List.of("method"), "gen", "graph", null,
                new DiffSeedRequest(null, null, paths),
                new DiffSummary(commit, "WORKTREE", 1, 1, 0, 0, List.of(), 1, List.of(), 0, Map.of(), null),
                Map.of("method", ranges));
    }

    @Test void fullProvenanceEvenBeyondFiveVisibleRangesIsBound() {
        var ranges = new ArrayList<SeedRange>();
        for (int n = 1; n <= 6; n++) ranges.add(new SeedRange("file", "BASE", 10 * n, 10 * n));
        var paths = List.of("file", "other");
        String original = diff("base", paths, ranges);
        assertThat(original).isNotEqualTo(explicit(List.of("method")));
        assertThat(original).isNotEqualTo(diff("other", paths, ranges));
        assertThat(original).isNotEqualTo(diff("base", List.of("file"), ranges));
        assertThat(original).isEqualTo(diff("base", List.of("other", "file", "other"), ranges));
        Collections.reverse(ranges);
        assertThat(original).isEqualTo(diff("base", paths, ranges));
        for (var change : List.of(new SeedRange("file", "HEAD", 60, 60),
                new SeedRange("file", "BASE", 60, 61), new SeedRange("file", "BASE", 59, 60),
                new SeedRange("other", "BASE", 60, 60))) {
            ranges.set(0, change);
            assertThat(diff("base", paths, ranges)).isNotEqualTo(original);
        }
    }
}
