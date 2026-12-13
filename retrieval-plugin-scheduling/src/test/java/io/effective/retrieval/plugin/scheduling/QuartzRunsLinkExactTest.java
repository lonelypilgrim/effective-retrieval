package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T039 (US2, AS-2, SC-002) — driving the REAL java-source extractor (test scope) over {@code quartz-jobs/}
 * mints the real {@code java.method} for {@code execute(JobExecutionContext)}; {@link SchedulingLinkExtractor}
 * then emits an EXACT {@code scheduling.runs} link from {@code scheduling.quartz_job:com.acme.ReindexJob} to
 * that method, with the exact target id, EXACT confidence, and no diagnostics for the resolved job.
 */
class QuartzRunsLinkExactTest {

    private List<Artifact> indexAll() {
        Path root = SchedulingFixtures.root("quartz-jobs");
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(root));
        artifacts.addAll(new ScheduledMethodArtifactExtractor().extract(root));
        return artifacts;
    }

    @Test
    void exactRunsLinkToExecuteMethod() {
        List<Artifact> artifacts = indexAll();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        Link reindex = links.stream()
                .filter(l -> l.sourceId().equals("scheduling.quartz_job:com.acme.ReindexJob"))
                .findFirst().orElseThrow();

        assertThat(reindex.type()).isEqualTo("scheduling.runs");
        assertThat(reindex.targetId()).isEqualTo("java.method:com.acme.ReindexJob#execute(JobExecutionContext)");
        assertThat(reindex.id()).isEqualTo(
                "scheduling.quartz_job:com.acme.ReindexJob"
                        + ":scheduling.runs:java.method:com.acme.ReindexJob#execute(JobExecutionContext)");
        assertThat(reindex.confidence().name()).isEqualTo("EXACT");

        // The SpringJob (extends QuartzJobBean) execute method also resolves EXACT.
        Link spring = links.stream()
                .filter(l -> l.sourceId().equals("scheduling.quartz_job:com.acme.SpringJob"))
                .findFirst().orElseThrow();
        assertThat(spring.confidence().name()).isEqualTo("EXACT");
        assertThat(spring.targetId()).isEqualTo("java.method:com.acme.SpringJob#execute(JobExecutionContext)");

        assertThat(diagnostics).isEmpty();
    }
}
