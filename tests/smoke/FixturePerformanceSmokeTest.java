package smoke;

import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FixturePerformanceSmokeTest {
    @Test
    void emptySearchCompletesWithinOneSecond() {
        long started = System.nanoTime();
        new LuceneArtifactSearch().search("missing", null, null, null);
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(1_000);
    }
}
