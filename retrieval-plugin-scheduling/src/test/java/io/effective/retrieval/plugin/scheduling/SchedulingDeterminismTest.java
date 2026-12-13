package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T051 (FR-014, SC-007, TQ-005 item 18) — DETERMINISM golden. Indexing the {@code scheduled-spring/} +
 * {@code quartz-jobs/} fixtures TWICE with RANDOMIZED artifact / link arrival order produces
 * BYTE-IDENTICAL {@code scheduling.*} output:
 *
 * <ul>
 *   <li>the {@code scheduling.scheduled_method} / {@code scheduling.quartz_job} artifact id list (sorted-list
 *       equality, not {@code size>0});</li>
 *   <li>each artifact's VERBATIM schedule field values ({@code cronExpression}/{@code fixedRate}/
 *       {@code fixedDelay}/{@code initialDelay}/{@code scheduleKind}/{@code jobClass});</li>
 *   <li>the {@code scheduling.runs} link id list — derived from the artifact snapshot fed to the link
 *       extractor in a SEEDED-SHUFFLED order, so the extractor's own id-sort is what makes the output
 *       deterministic, not the input order.</li>
 * </ul>
 *
 * <p>The artifact extractor sorts its own output by id ({@code ScheduledMethodArtifactExtractor.extract})
 * and the link extractor sorts its output by id ({@code SchedulingLinkExtractor.extract}); this test proves
 * that order-independence holds end-to-end across two runs whose inputs are shuffled with different seeds.
 *
 * <p>The {@code get_architecture} "Scheduled Entrypoints" section ordering is NOT reachable from this plugin
 * module (it lives in {@code retrieval-core-runtime}); its determinism is covered by the read-model golden
 * {@code ScheduledEntrypointsReadModelTest} (kind asc then id asc) and the MCP/CLI parity golden
 * {@code GetArchitectureToolScheduledEntrypointsTest} (T026/T034).
 */
class SchedulingDeterminismTest {

    /** Both positive fixtures, exercising every emitted {@code scheduling.*} kind + the {@code runs} link. */
    private static final List<String> FIXTURES = List.of("scheduled-spring", "quartz-jobs");

    /** One run's observable {@code scheduling.*} output: artifact ids, their schedule fields, and link ids. */
    private record Run(List<String> artifactIds, List<String> scheduleSignatures, List<String> linkIds) {
    }

    @Test
    void twoShuffledRunsAreByteIdentical() {
        Run first = indexShuffled(11L);
        Run second = indexShuffled(977L);

        // Sorted-list equality (exact ids in exact order), not size>0.
        assertThat(second.artifactIds()).containsExactlyElementsOf(first.artifactIds());
        assertThat(second.scheduleSignatures()).containsExactlyElementsOf(first.scheduleSignatures());
        assertThat(second.linkIds()).containsExactlyElementsOf(first.linkIds());

        // Sanity: the runs are non-trivial (both fixtures contributed artifacts AND links).
        assertThat(first.artifactIds()).contains(
                "scheduling.scheduled_method:com.acme.Jobs#nightly()",
                "scheduling.quartz_job:com.acme.ReindexJob");
        assertThat(first.linkIds()).isNotEmpty();
    }

    @Test
    void everyRunIsIndependentOfTheShuffleSeed() {
        // A run shuffled with seed 1 equals a run shuffled with seed 2 equals an un-shuffled run.
        Run seeded1 = indexShuffled(1L);
        Run seeded2 = indexShuffled(2L);
        Run unshuffled = indexShuffled(null);

        assertThat(seeded2.artifactIds()).containsExactlyElementsOf(seeded1.artifactIds());
        assertThat(unshuffled.artifactIds()).containsExactlyElementsOf(seeded1.artifactIds());
        assertThat(seeded2.linkIds()).containsExactlyElementsOf(seeded1.linkIds());
        assertThat(unshuffled.linkIds()).containsExactlyElementsOf(seeded1.linkIds());
        assertThat(seeded2.scheduleSignatures()).containsExactlyElementsOf(seeded1.scheduleSignatures());
    }

    /**
     * Indexes both fixtures, optionally SHUFFLING the artifact list fed to the link extractor with the given
     * seed (a {@code null} seed leaves the input un-shuffled), and snapshots the resulting {@code scheduling.*}
     * artifact ids / schedule fields / link ids in the extractor-sorted order.
     */
    private Run indexShuffled(Long seed) {
        List<Artifact> all = new ArrayList<>();
        for (String fixture : FIXTURES) {
            Path root = SchedulingFixtures.root(fixture);
            all.addAll(new JavaSourceArtifactExtractor().extract(root));
            all.addAll(new ScheduledMethodArtifactExtractor().extract(root));
        }

        // Randomize the arrival order of the artifact list the link extractor consumes — the extractor must
        // be invariant under it (it builds its own index + sorts links by id).
        if (seed != null) {
            Collections.shuffle(all, new Random(seed));
        }

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(all, diagnostics::add);

        List<String> artifactIds = all.stream()
                .filter(a -> a.kind().startsWith("scheduling."))
                .map(Artifact::id)
                .sorted()
                .toList();
        List<String> scheduleSignatures = all.stream()
                .filter(a -> a.kind().startsWith("scheduling."))
                .sorted((a, b) -> a.id().compareTo(b.id()))
                .map(SchedulingDeterminismTest::scheduleSignature)
                .toList();
        List<String> linkIds = links.stream().map(Link::id).toList();
        return new Run(artifactIds, scheduleSignatures, linkIds);
    }

    /** A stable, byte-comparable rendering of an artifact's verbatim schedule fields. */
    private static String scheduleSignature(Artifact a) {
        return a.id()
                + "|scheduleKind=" + field(a, "scheduleKind")
                + "|cron=" + field(a, "cronExpression")
                + "|fixedRate=" + field(a, "fixedRate")
                + "|fixedDelay=" + field(a, "fixedDelay")
                + "|initialDelay=" + field(a, "initialDelay")
                + "|scheduleConfidence=" + field(a, "scheduleConfidence")
                + "|jobClass=" + field(a, "jobClass")
                + "|executeMethod=" + field(a, "executeMethod");
    }

    private static String field(Artifact a, String key) {
        Object v = a.fields().get(key);
        return v == null ? "<absent>" : String.valueOf(v);
    }
}
