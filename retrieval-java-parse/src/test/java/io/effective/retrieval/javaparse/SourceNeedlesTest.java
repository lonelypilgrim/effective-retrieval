package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T059/T060, FR-025/FR-025a/FR-025b) — the byte scan that lets an extractor skip a file
 * it cannot possibly match.
 *
 * <p><b>Two properties, and the second is why this test exists.</b> The scan must be correct — a file
 * containing the construct must always be parsed — and it must be CHEAP. The source branch read the
 * whole file into a {@code byte[]} to decide, which on the very generated sources this feature exists
 * to survive allocates a megabyte per consulting extractor, several times over, to decide not to
 * parse. A needle that allocates the file it is avoiding is not a heap fix.
 */
class SourceNeedlesTest {

    @Test
    void matchesANeedleAnywhereInTheFile(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\n@Service\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file, "Service")).isTrue();
    }

    @Test
    void doesNotMatchWhenNoNeedleIsPresent(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file, "Service", "Repository")).isFalse();
    }

    @Test
    void anEmptyNeedleSetMatchesEverything(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("A.java");
        Files.writeString(file, "package p;\nclass A {}\n");
        assertThat(SourceNeedles.containsAny(file)).isTrue();
    }

    @Test
    void anUnreadableFileFallsThroughRatherThanBeingTreatedAsNonMatching(@TempDir Path dir) {
        // FR-026: the scan must not swallow an IO problem into "no match", which would silently drop
        // the file. The caller keeps its existing read-failure path.
        assertThat(SourceNeedles.containsAny(dir.resolve("does-not-exist.java"), "Service")).isTrue();
    }

    @Test
    void aNeedleSpanningAChunkBoundaryIsStillFound(@TempDir Path dir) throws IOException {
        // The streaming scan reads in fixed-size chunks; without an overlap between them a needle
        // that straddles a boundary would be missed, which is a silent fact loss on exactly the large
        // files this scan exists for.
        //
        // THIS FIXTURE USED TO PROVE NOTHING. It built an 11-byte header plus CHUNK_BYTES - 5 filler,
        // putting the needle at byte 8198 with the boundary at 8192 — the needle sat wholly inside
        // the second chunk and never straddled anything. Setting `overlap = 0` in production, i.e.
        // deleting the mechanism outright, left all nine tests in this class green. So the offset is
        // computed from the constants now, and ASSERTED, rather than being an arithmetic
        // coincidence a later edit can quietly break.
        String needle = "Scheduled";
        String header = "package p;\n";
        // Straddle: start the needle 4 bytes before the boundary so it spans 8188..8196.
        int needleStart = SourceNeedles.CHUNK_BYTES - 4;
        Path file = dir.resolve("Big.java");
        StringBuilder text = new StringBuilder(header);
        text.append("x".repeat(needleStart - header.length()));
        text.append(needle);
        text.append("y".repeat(1_000));
        Files.writeString(file, text.toString());

        assertThat(text.indexOf(needle))
                .as("the needle must START before the %d-byte boundary", SourceNeedles.CHUNK_BYTES)
                .isLessThan(SourceNeedles.CHUNK_BYTES);
        assertThat(text.indexOf(needle) + needle.length())
                .as("...and END after it, or this fixture cannot exercise the overlap at all")
                .isGreaterThan(SourceNeedles.CHUNK_BYTES);

        assertThat(SourceNeedles.containsAny(file, needle))
                .as("a needle straddling the chunk boundary at %d bytes", SourceNeedles.CHUNK_BYTES)
                .isTrue();
    }

    @Test
    void theScanStopsReadingOnceItHasMatched(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Early.java");
        Files.writeString(file, "@Scheduled\n" + "x".repeat(2_000_000));

        SourceNeedles.Scan scan = SourceNeedles.scan(file, 0, "Scheduled");

        assertThat(scan.mayMatch()).isTrue();
        assertThat(scan.bytesRead())
                .as("an early match must not require reading the remaining two megabytes")
                .isLessThan(Files.size(file) / 2);
    }

    @Test
    void theScanNeverBuffersTheWholeFileEvenWhenNothingMatches(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("None.java");
        Files.writeString(file, "x".repeat(1_000_000));

        SourceNeedles.Scan scan = SourceNeedles.scan(file, 0, "Scheduled");

        assertThat(scan.mayMatch()).isFalse();
        assertThat(scan.peakBufferBytes())
                .as("the scan holds a fixed-size window, never the file — this is the property the "
                        + "source branch's readAllBytes implementation did not have")
                .isLessThanOrEqualTo(SourceNeedles.CHUNK_BYTES * 2L);
    }

    @Test
    void aFileAtOrAboveTheParseCapIsNotScannedAtAll(@TempDir Path dir) throws IOException {
        // It will be refused regardless, so reading it to decide whether to parse it is pure waste
        // (FR-025b).
        Path file = dir.resolve("Huge.java");
        Files.writeString(file, "@Scheduled\n" + "x".repeat(200_000));

        SourceNeedles.Scan scan = SourceNeedles.scan(file, 131_072, "Scheduled");

        assertThat(scan.skippedForSize()).isTrue();
        assertThat(scan.bytesRead()).isZero();
        assertThat(scan.mayMatch())
                .as("the answer is 'let the caller proceed'; the parse seam then refuses it once, "
                        + "with the diagnostic that names the cap")
                .isTrue();
    }

    @Test
    void aCapOfZeroMeansScanEverything(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Big.java");
        Files.writeString(file, "x".repeat(200_000));

        SourceNeedles.Scan scan = SourceNeedles.scan(file, 0, "Scheduled");

        assertThat(scan.skippedForSize()).isFalse();
        assertThat(scan.bytesRead()).isPositive();
    }
}
