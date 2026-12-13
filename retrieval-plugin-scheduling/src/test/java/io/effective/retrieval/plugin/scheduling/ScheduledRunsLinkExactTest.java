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
 * T022 (US1, AS-2, SC-001) — driving the REAL java-source extractor (test scope) over the
 * {@code scheduled-spring} fixture mints real {@code java.method} targets; {@link SchedulingLinkExtractor}
 * then emits the EXACT self {@code scheduling.runs} link to the annotated method, with the exact link id,
 * EXACT confidence, annotation-line evidence, and NO diagnostics.
 */
class ScheduledRunsLinkExactTest {

    private List<Artifact> indexAll() {
        Path root = SchedulingFixtures.root("scheduled-spring");
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(root));
        artifacts.addAll(new ScheduledMethodArtifactExtractor().extract(root));
        return artifacts;
    }

    @Test
    void exactSelfRunsLinkToTheAnnotatedMethodWithNoDiagnostics() {
        List<Artifact> artifacts = indexAll();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        Link nightly = links.stream()
                .filter(l -> l.sourceId().equals("scheduling.scheduled_method:com.acme.Jobs#nightly()"))
                .findFirst().orElseThrow();

        assertThat(nightly.type()).isEqualTo("scheduling.runs");
        assertThat(nightly.targetId()).isEqualTo("java.method:com.acme.Jobs#nightly()");
        assertThat(nightly.id()).isEqualTo(
                "scheduling.scheduled_method:com.acme.Jobs#nightly()"
                        + ":scheduling.runs:java.method:com.acme.Jobs#nightly()");
        assertThat(nightly.confidence().name()).isEqualTo("EXACT");
        assertThat(nightly.evidence()).hasSize(1);
        assertThat(nightly.evidence().get(0).lineStart()).isEqualTo(7);
        assertThat(nightly.evidence().get(0).producer()).isEqualTo("scheduling");

        assertThat(diagnostics).isEmpty();
    }
}
