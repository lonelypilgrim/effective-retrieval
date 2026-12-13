package io.effective.retrieval.tests.trace;

import io.effective.retrieval.mcp.trace.TraceConfigResources;
import io.effective.retrieval.mcp.trace.TraceHeader;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T015 / guard <strong>C8</strong> / SC-008 — feature 375's COMMITTED {@code schemaVersion: 1}
 * corpus still reads in full under the post-381 reader, with an UNCHANGED entry count.
 *
 * <p><strong>Why this is not optional.</strong> The shipped reader compared {@code schemaVersion}
 * with strict equality, so raising the producer's constant to 2 without widening the reader to a
 * declared SET would have made this reader discard every one of these files with reason
 * {@code unknown schemaVersion} — deleting the evidence base feature 381 was built on
 * ({@code specs/375-trace-consumer-readout/evidence/g7c-content-leg-probe.md}).
 *
 * <p><strong>The expected entry count is DERIVED BY ENUMERATION from the corpus itself</strong>
 * (TQ-004): the files are read and their {@code kind:"entry"} lines counted, then compared with
 * what the reader publishes. A hard-coded number would be a state pin (FR-019), and one taken from
 * the reader would be the reader auditing itself.
 */
class CensusVersionSetCompatibilityTest {

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }

    private static Path corpus() {
        return repoRoot().resolve("retrieval-tests/src/test/resources/public-inputs/trace-corpus");
    }

    private static List<Path> records() throws IOException {
        try (var stream = Files.list(corpus())) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList();
        }
    }

    @Test
    void theCommittedCorpusIsPresentAndDeclaresAVersionInTheSupportedSet() throws Exception {
        // A guard whose input is absent FAILS; it does not skip. The corpus is committed evidence.
        List<Path> records = records();
        assertThat(records).as("feature 375's committed corpus at %s", corpus()).isNotEmpty();
        for (Path record : records) {
            String header = Files.readAllLines(record, StandardCharsets.UTF_8).get(0);
            assertThat(header).contains("\"schemaVersion\":1");
        }
        assertThat(TraceSummariser.SUPPORTED_SCHEMA_VERSIONS)
                .as("the declared set must keep the legacy version AND the producer's own")
                .contains(1, TraceHeader.SCHEMA_VERSION);
    }

    @Test
    void everyEntryOfTheVersionOneCorpusStillReadsAndNothingIsDiscarded() throws Exception {
        int enumerated = 0;
        for (Path record : records()) {
            for (String line : Files.readAllLines(record, StandardCharsets.UTF_8)) {
                if (line.contains("\"kind\":\"entry\"")) {
                    enumerated++;
                }
            }
        }
        assertThat(enumerated).as("a zero-entry read is a refusal, not a pass").isPositive();

        TraceSummariser.Summary summary =
                new TraceSummariser(TraceConfigResources.load()).summarise(corpus());
        assertThat(summary.entriesRead()).isEqualTo(enumerated);
        assertThat(summary.entriesDiscarded()).isZero();
        assertThat(summary.discardReasons()).isEmpty();
        assertThat(summary.sessionsRead()).isEqualTo(records().size());
    }

    @Test
    void theVersionOneCorpusReportsItsCensusAsNotTakenAndNeverAsUnavailable() throws Exception {
        // A version-1 producer emitted no census. That is the FOURTH outcome -- an absence -- and
        // it must not be reported as `unavailable`, which means "we tried and could not find out".
        TraceSummariser.Summary summary =
                new TraceSummariser(TraceConfigResources.load()).summarise(corpus());
        assertThat(summary.censuses()).hasSize(records().size());
        assertThat(summary.censuses()).allSatisfy(census -> {
            assertThat(census.line()).isNull();
            assertThat(census.refusalReason()).isNull();
            assertThat(census.present()).isFalse();
        });
    }
}
