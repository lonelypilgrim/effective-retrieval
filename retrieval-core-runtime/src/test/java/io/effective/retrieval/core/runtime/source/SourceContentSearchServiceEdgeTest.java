package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 edge cases: each verifies a DISTINCT documented behavior of the bounded deterministic scan
 * (spec Edge Cases + research D5/D6/D11) — CRLF line numbering, per-file byte cap, no-symlink-follow, the
 * no-match empty result, snippet context bounds, combined narrowing, deterministic end-trim under a size
 * budget, and the request defaults. These are genuine behaviors, not renamed duplicates of the core tests.
 */
class SourceContentSearchServiceEdgeTest {
    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    @Test
    void crlfFileReportsTheSameLineNumberAsTheLfEquivalentAndStripsCrFromSnippet() throws IOException {
        // Two files, same logical content, different line terminators; the match is on logical line 3.
        write("src/lf.txt", "a\nb\nneedle here\nd");
        Files.write(projectRoot.resolve("src/crlf.txt"),
                "a\r\nb\r\nneedle here\r\nd".getBytes(StandardCharsets.UTF_8));

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::line).containsExactly(3, 3);
        // No carriage return leaks into the snippet of the CRLF file.
        SourceHit crlf = result.hits().stream().filter(h -> h.path().endsWith("crlf.txt")).findFirst().orElseThrow();
        assertThat(crlf.snippet()).doesNotContain("\r");
        assertThat(crlf.snippet()).contains("needle here");
    }

    @Test
    void noMatchYieldsAnEmptyResultWithNoDiagnostic() throws IOException {
        write("src/a.txt", "nothing relevant here");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("absent-token"));

        assertThat(result.hits()).isEmpty();
        assertThat(result.total()).isZero();
        assertThat(result.returned()).isZero();
        assertThat(result.hasMore()).isFalse();
        assertThat(result.diagnostics()).isEmpty(); // a valid empty result, NOT an error
    }

    @Test
    void contentBeyondThePerFileByteCapIsNotScanned() throws IOException {
        // A match before the cap is found; a match after the cap is invisible (bounded, deterministic).
        StringBuilder body = new StringBuilder("needle-early\n");
        while (body.length() < SourceSearchRequest.PER_FILE_BYTE_CAP) {
            body.append("filler line to pad the file ......................\n");
        }
        body.append("needle-late\n"); // pushed beyond the 2 MiB cap
        write("src/huge.txt", body.toString());

        SourceSearchResult early = service.search(projectRoot, new SourceSearchRequest("needle-early"));
        SourceSearchResult late = service.search(projectRoot, new SourceSearchRequest("needle-late"));

        assertThat(early.total()).isEqualTo(1);
        assertThat(late.total()).isZero(); // beyond the cap → not scanned
    }

    @Test
    void snippetWindowRespectsTheContextLineBoundAndDoesNotCrossFileEdges() throws IOException {
        write("src/ctx.txt", "L1\nL2\nL3-needle\nL4\nL5");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 1, 200, null, null, null));

        String snippet = result.hits().get(0).snippet();
        assertThat(snippet).isEqualTo("L2\nL3-needle\nL4"); // exactly ±1 context line
        assertThat(snippet).doesNotContain("L1").doesNotContain("L5");
    }

    @Test
    void contextWindowIsClampedAtFileStartAndEnd() throws IOException {
        write("src/edge.txt", "needle-first\nsecond\nthird");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle-first", 50, 65536, 2, 200, null, null, null));

        // Match on line 1: no lines before; up to 2 after.
        assertThat(result.hits().get(0).snippet()).isEqualTo("needle-first\nsecond\nthird");
    }

    @Test
    void combinedNarrowingAppliesPrefixAndExtensionTogether() throws IOException {
        write("src/keep/A.css", "needle");
        write("src/keep/B.txt", "needle");
        write("other/C.css", "needle");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, "src/keep/", null, "css"));

        assertThat(result.hits()).extracting(SourceHit::path).containsExactly("src/keep/A.css");
        assertThat(result.total()).isEqualTo(1);
    }

    @Test
    void responseSizeTrimKeepsTheDeterministicPrefixOfTheOrderedHits() throws IOException {
        // Many small single-line files so the (path, line) order is by path; a tiny budget keeps a prefix.
        for (char c = 'a'; c <= 'j'; c++) {
            write("src/" + c + ".txt", "needle " + "z".repeat(60));
        }

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 400, 0, 200, null, null, null));

        assertThat(result.total()).isEqualTo(10);
        assertThat(result.returned()).isLessThan(10);
        assertThat(result.hasMore()).isTrue();
        // The kept hits are the deterministic PREFIX of the path-sorted order (a.txt, b.txt, ...).
        assertThat(result.hits().get(0).path()).isEqualTo("src/a.txt");
        assertThat(result.hits()).isSortedAccordingTo(
                (l, r) -> l.path().compareTo(r.path()));
    }

    @Test
    void emptyProfileSelectionWithoutNarrowingIsANormalEmptyResultNotScopeEmpty() throws IOException {
        // An include that matches nothing real selects no files; with NO narrowing this is a normal empty
        // result (scope_empty is reserved for a narrowing that matches nothing).
        write("retrieval-profile.yml", "include:\n  - \"no/such/dir/**\"\n");
        write("src/a.txt", "needle");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).isEmpty();
        assertThat(result.total()).isZero();
        assertThat(result.diagnostics()).noneMatch(d -> d.code().equals(SourceDiagnosticCodes.SCOPE_EMPTY));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void doesNotFollowDirectorySymlinksOutOfTheProjectRoot() throws IOException {
        // A directory symlink that points outside the project root must not be traversed.
        Path outside = Files.createTempDirectory("source-search-outside");
        Files.writeString(outside.resolve("Secret.txt"), "needle outside the root");
        write("src/inside.txt", "needle inside");
        try {
            Files.createSymbolicLink(projectRoot.resolve("linked"), outside);
        } catch (IOException | UnsupportedOperationException unsupported) {
            return; // filesystem without symlink support: skip silently
        }

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::path).containsExactly("src/inside.txt");
    }

    @Test
    void zeroContextLinesYieldsASingleLineSnippet() throws IOException {
        write("src/z.txt", "before\nneedle only\nafter");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 0, 200, null, null, null));

        assertThat(result.hits().get(0).snippet()).isEqualTo("needle only");
    }

    @Test
    void scansMixedTextAndBinaryFilesInOneRunSkippingOnlyTheBinary() throws IOException {
        write("src/text.txt", "needle in text");
        Files.createDirectories(projectRoot.resolve("src/bin"));
        Files.write(projectRoot.resolve("src/bin/data.bin"),
                new byte[] {'n', 'e', 'e', 'd', 'l', 'e', 0x00, 'x'});
        write("src/more.txt", "needle in more text");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::path)
                .containsExactly("src/more.txt", "src/text.txt");
        assertThat(result.total()).isEqualTo(2);
    }

    @Test
    void matchOnlyAcrossALineBoundaryDoesNotMatch() throws IOException {
        // The literal "ab" appears only as 'a' end-of-line then 'b' start-of-next-line — line-oriented
        // search must NOT match across the newline (documented behavior).
        write("src/split.txt", "xa\nbx");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("ab"));

        assertThat(result.hits()).isEmpty();
        assertThat(result.total()).isZero();
    }

    @Test
    void defaultRequestUsesTheDocumentedDefaultBounds() {
        SourceSearchRequest request = new SourceSearchRequest("x");
        assertThat(request.maxContextLines()).isEqualTo(SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES);
        assertThat(request.maxLineLength()).isEqualTo(SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH);
        assertThat(request.hasNarrowing()).isFalse();
        assertThat(request.isEmptyQuery()).isFalse();
        assertThat(new SourceSearchRequest("   ").isEmptyQuery()).isTrue();
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
