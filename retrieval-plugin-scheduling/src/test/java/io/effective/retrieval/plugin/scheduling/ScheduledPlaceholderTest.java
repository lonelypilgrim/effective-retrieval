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
 * T045 (US3, TQ-005 items 4+5, SC-004) — placeholder-schedule honesty over {@code scheduled-placeholder/}:
 * a {@code ${...}} cron, a {@code fixedRateString="${rate}"}, and a {@code fixedDelay="${delay}"} each keep
 * their text VERBATIM, mark {@code scheduleConfidence=INFERRED}, and emit exactly ONE
 * {@code scheduling.cron_placeholder_unresolved} (INFO) per method — while the self {@code scheduling.runs}
 * link stays EXACT (the placeholder affects the schedule fact only, not the target method).
 */
class ScheduledPlaceholderTest {

    private final ScheduledMethodArtifactExtractor extractor = new ScheduledMethodArtifactExtractor();

    private List<Artifact> extract(List<Diagnostic> sink) {
        Path root = SchedulingFixtures.root("scheduled-placeholder");
        return extractor.extract(root, null, relativePath -> true, sink::add);
    }

    private Artifact byId(List<Artifact> artifacts, String id) {
        return artifacts.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void cronPlaceholderKeptVerbatimInferredWithOneDiagnostic() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Artifact nightly = byId(extract(diagnostics),
                "scheduling.scheduled_method:com.acme.Externalized#nightly()");

        assertThat(nightly.fields())
                .containsEntry("scheduleKind", "cron")
                .containsEntry("cronExpression", "${job.nightly.cron}")
                .containsEntry("scheduleConfidence", "INFERRED");

        List<Diagnostic> forNightly = diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.cron_placeholder_unresolved"))
                .filter(d -> d.affectedArtifactIds().contains(nightly.id()))
                .toList();
        assertThat(forNightly).hasSize(1);
        assertThat(forNightly.get(0).severity().name()).isEqualTo("INFO");
        assertThat(forNightly.get(0).details()).containsEntry("member", "cron")
                .containsEntry("value", "${job.nightly.cron}");
    }

    @Test
    void fixedRateStringPlaceholderVerbatimInferred() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Artifact polling = byId(extract(diagnostics),
                "scheduling.scheduled_method:com.acme.Externalized#polling()");

        assertThat(polling.fields())
                .containsEntry("scheduleKind", "fixedRate")
                .containsEntry("fixedRate", "${rate}")
                .containsEntry("cronExpression", "")
                .containsEntry("scheduleConfidence", "INFERRED");

        assertThat(diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.cron_placeholder_unresolved"))
                .filter(d -> d.affectedArtifactIds().contains(polling.id()))
                .count()).isEqualTo(1);
    }

    @Test
    void fixedDelayPlaceholderVerbatimInferred() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Artifact delayed = byId(extract(diagnostics),
                "scheduling.scheduled_method:com.acme.Externalized#delayed()");

        assertThat(delayed.fields())
                .containsEntry("scheduleKind", "fixedDelay")
                .containsEntry("fixedDelay", "${delay}")
                .containsEntry("scheduleConfidence", "INFERRED");

        assertThat(diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.cron_placeholder_unresolved"))
                .filter(d -> d.affectedArtifactIds().contains(delayed.id()))
                .count()).isEqualTo(1);
    }

    @Test
    void exactlyThreePlaceholderDiagnosticsAndAllSelfLinksStayExact() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new ArrayList<>(extract(diagnostics));
        // The real java-source methods make the self links resolvable.
        Path root = SchedulingFixtures.root("scheduled-placeholder");
        artifacts.addAll(new JavaSourceArtifactExtractor().extract(root));

        assertThat(diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.cron_placeholder_unresolved"))
                .count()).isEqualTo(3);

        List<Diagnostic> linkDiagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, linkDiagnostics::add);
        List<Link> runs = links.stream()
                .filter(l -> l.type().equals("scheduling.runs"))
                .toList();
        assertThat(runs).hasSize(3);
        assertThat(runs).allSatisfy(l -> assertThat(l.confidence().name()).isEqualTo("EXACT"));
        assertThat(linkDiagnostics).isEmpty();
    }
}
