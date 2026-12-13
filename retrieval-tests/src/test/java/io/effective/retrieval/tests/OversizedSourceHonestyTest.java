package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T038/T041/T042, FR-009/FR-010/FR-011, RC-004) — a file the indexer declines to read
 * is reported honestly, once, and by nobody else.
 *
 * <p><b>The defect this pins.</b> Six production extractors map {@code !parsed.success()} to a
 * parse-FAILURE diagnostic reading "Unable to parse Java source file — fix Java syntax errors".
 * A size refusal is not a syntax error, and without the guard added by this feature every refused
 * file would produce up to six such WARNs. On the camel corpus that is 53 files, so roughly three
 * hundred diagnostics telling an operator their healthy corpus is broken — while the run's ACTUAL
 * message, one INFO naming the cap and the key that changes it, drowns in them.
 *
 * <p>The second half of the honesty claim is the census: a refused file must be counted as
 * non-contributing (feature 345's instrument), not quietly excluded from the denominator.
 */
class OversizedSourceHonestyTest {

    @TempDir
    Path projectRoot;

    @Test
    void anOversizedSourceIsRefusedOnceAndNeverCalledASyntaxError() throws IOException {
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>big</artifactId><version>1</version></project>
                """);
        // A file every needled extractor would want to look at: it carries a Spring stereotype, a JPA
        // annotation and a scheduled method, so the refusal is exercised through several consumers.
        String padding = "// " + "x".repeat(140_000);
        write("src/main/java/app/Generated.java", """
                package app;

                import org.springframework.stereotype.Service;
                import jakarta.persistence.Entity;
                import org.springframework.scheduling.annotation.Scheduled;

                @Service
                @Entity
                public class Generated {
                    @Scheduled(cron = "0 0 * * * *")
                    public void sweep() {
                    }
                }
                """ + padding);
        write("src/main/java/app/Small.java", """
                package app;
                public class Small {
                    public void ok() {
                    }
                }
                """);
        // The positive control's subject: a file that genuinely does not parse.
        write("src/main/java/app/Broken.java", """
                package app;
                public class Broken { this is not java }
                """);
        write("retrieval-profile.yml", """
                pluginSettings:
                  java-parse:
                    parseMaxFileBytes: 131072
                """);

        IndexingManifest manifest = index();
        List<Diagnostic> diagnostics = manifest.diagnostics();

        List<Diagnostic> refusals = diagnostics.stream()
                .filter(d -> "java.parse.file-too-large".equals(d.code()))
                .toList();
        assertThat(refusals)
                .as("exactly one refusal for the one oversized file, no matter how many extractors "
                        + "consulted it (FR-011)")
                .hasSize(1);
        assertThat(refusals.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(refusals.get(0).details()).containsEntry("capBytes", 131072L);

        assertThat(diagnostics)
                .as("no extractor may report the refused file as a parse/syntax failure (FR-010) — "
                        + "these are the six sites the 347 consumer audit found")
                .filteredOn(d -> d.severity() == DiagnosticSeverity.WARN)
                .noneMatch(d -> mentionsGenerated(d) && looksLikeParseFailure(d));

        // POSITIVE CONTROL, and a RETRACTION of what an earlier revision of this comment claimed.
        //
        // The control shows the pipeline surfaces parse failures at all. This comment previously went
        // on to say that the negative above "does not discriminate", because deliberately removing
        // the guard from JavaSourceArtifactExtractor had left the test green. That was FALSE, and the
        // cause is worth knowing: retrieval-tests depends on the SHADED retrieval-distribution jar,
        // which carries a copy of every module class and shadows it on the classpath. A targeted
        // `-pl <module> install` therefore never reaches this test — the sabotage was compiled,
        // installed, and then not loaded. Re-run after a full `install`, removing that same guard
        // fails this assertion immediately.
        //
        // Two conclusions in this feature's records were drawn from that flawed method and are
        // corrected in measurements/parse-consumers.md and measurements/test-quality-review.md.
        assertThat(diagnostics)
                .as("positive control: a real syntax error IS reported by this harness, so the "
                        + "negative assertion above is live rather than vacuous")
                .anyMatch(d -> String.valueOf(d.sourceLocation()).contains("Broken.java")
                        && looksLikeParseFailure(d));

        // The small file next to it is unaffected: a refusal skips ONE file, it does not abort the walk.
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .as("the rest of the corpus still indexes")
                .anyMatch(id -> id.contains("app.Small"));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .as("and the refused file contributes nothing, rather than contributing partially")
                .noneMatch(id -> id.contains("app.Generated"));
    }

    @Test
    void aRefusedFileIsCountedAsNonContributingRatherThanExcluded() throws IOException {
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>big</artifactId><version>1</version></project>
                """);
        write("src/main/java/app/Generated.java",
                "package app;\npublic class Generated {}\n// " + "x".repeat(140_000));
        write("src/main/java/app/Small.java", "package app;\npublic class Small {}\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n  java-parse:\n    parseMaxFileBytes: 131072\n");

        IndexingManifest manifest = index();

        // RC-004 / feature 345: the census denominator still sees the file (the walk found it and an
        // extractor claimed its type domain); the numerator does not. Reporting a smaller denominator
        // instead would hide the loss, which is the failure mode 345 exists to prevent.
        var census = manifest.coverageCensus();
        assertThat(census).as("the run published a coverage census").isNotNull();
        assertThat(census.completenessDenominator())
                .as("the refused file is still in the type domain — it is a Java file an extractor "
                        + "claims, and hiding it from the denominator would conceal the refusal")
                .isGreaterThan(census.completenessNumerator());
    }

    @Test
    void anOversizedEndpointFileIsRefusedHonestlyToo() throws IOException {
        // The first fixture carries @Service / @Entity / @Scheduled, so it exercises the bean, JPA and
        // scheduling consumers. The diff gate pointed out that an oversized @RestController or
        // configured-entrypoint file takes DIFFERENT consumers, and a claim about "every extractor"
        // that only ever runs three of them is a claim about three of them.
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>big</artifactId><version>1</version></project>
                """);
        write("src/main/java/app/HugeController.java", """
                package app;

                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;

                @RestController
                public class HugeController {
                    @GetMapping("/things")
                    public String things() {
                        return "";
                    }
                }
                """ + "// " + "x".repeat(140_000));
        write("retrieval-profile.yml", """
                pluginSettings:
                  java-parse:
                    parseMaxFileBytes: 131072
                """);

        IndexingManifest manifest = index();

        assertThat(manifest.diagnostics())
                .filteredOn(d -> "java.parse.file-too-large".equals(d.code()))
                .as("one refusal for the one oversized file")
                .hasSize(1);
        assertThat(manifest.diagnostics())
                .filteredOn(d -> d.severity() == DiagnosticSeverity.WARN)
                .as("and no consumer on the endpoint path calls it a syntax error")
                .noneMatch(d -> (String.valueOf(d.message()) + String.valueOf(d.sourceLocation()))
                        .contains("HugeController.java") && looksLikeParseFailure(d));

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .as("and it contributes nothing at all, rather than a partial endpoint")
                .noneMatch(id -> id.contains("HugeController"));
    }

    /**
     * Feature 379 (US4, T062 as re-scoped): the run-level refusal receipt reaches the PERSISTED
     * manifest exactly once, through the real coordinator and every shipped plugin, and reconciles
     * with the per-file receipts beside it.
     *
     * <p><b>Why the manifest and not CLI {@code status} / MCP.</b> The spec's scenario 4 named those
     * two surfaces, on a false premise: neither publishes INFO diagnostics. MCP's
     * {@code filteredDiagnosticPayloads} keeps ERROR and WARN only, and CLI {@code status} lists
     * diagnostics only when an index-failure code is present. So the existing per-file receipt does not
     * reach them either. The manifest is where both receipts live, and where feature 379's census
     * reads them.
     */
    @Test
    void theRefusalReceiptLandsInThePersistedManifestOnceAndReconcilesWithThePerFileReceipts()
            throws IOException {
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>big</artifactId><version>1</version></project>
                """);
        write("src/main/java/app/Generated.java",
                "package app;\npublic class Generated {}\n// " + "x".repeat(140_000));
        write("src/main/java/app/AlsoGenerated.java",
                "package app;\npublic class AlsoGenerated {}\n// " + "y".repeat(150_000));
        write("src/main/java/app/Small.java", "package app;\npublic class Small {}\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n  java-parse:\n    parseMaxFileBytes: 131072\n");

        index();
        IndexingManifest persisted = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow(() -> new AssertionError("the run persisted no manifest"));

        List<Diagnostic> perFile = persisted.diagnostics().stream()
                .filter(d -> "java.parse.file-too-large".equals(d.code())).toList();
        List<Diagnostic> summaries = persisted.diagnostics().stream()
                .filter(d -> "java.parse.file-too-large.summary".equals(d.code())).toList();
        assertThat(perFile).as("two oversized files, one receipt each").hasSize(2);
        assertThat(summaries)
                .as("one aggregate per run, however many extractors consulted the parse seam")
                .hasSize(1);

        Diagnostic summary = summaries.get(0);
        assertThat(summary.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(summary.producer()).isEqualTo(perFile.get(0).producer());
        long expectedBytes = Files.size(projectRoot.resolve("src/main/java/app/Generated.java"))
                + Files.size(projectRoot.resolve("src/main/java/app/AlsoGenerated.java"));
        assertThat(((Number) summary.details().get("refusedCount")).longValue()).isEqualTo(2L);
        assertThat(((Number) summary.details().get("refusedBytes")).longValue()).isEqualTo(expectedBytes);
        assertThat(((Number) summary.details().get("capBytes")).longValue()).isEqualTo(131_072L);
        assertThat(summary.details().get("capEnabled")).isEqualTo(true);
    }

    private boolean mentionsGenerated(Diagnostic diagnostic) {
        String haystack = String.valueOf(diagnostic.message()) + " " + String.valueOf(diagnostic.sourceLocation());
        return haystack.contains("Generated.java");
    }

    private boolean looksLikeParseFailure(Diagnostic diagnostic) {
        String code = String.valueOf(diagnostic.code()).toLowerCase(Locale.ROOT);
        String message = String.valueOf(diagnostic.message()).toLowerCase(Locale.ROOT);
        return code.contains("parse_fail") || code.contains("parse-fail") || code.contains("parse_failed")
                || message.contains("unable to parse");
    }

    private IndexingManifest index() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
