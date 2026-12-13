package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.SourceDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.GeneratedDirExcludes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105: deterministic, bounded source-content search over the project's selected file set, reusing
 * the Feature-098/104 FileSelector + default generated-dir excludes + secret-skip. US1 (hit shape,
 * determinism, line-not-occurrence, empty query), US3 (exclude/secret/binary skip, explicit-profile
 * parity), US4 (cap + total/returned/hasMore, narrowing, ceiling clamp, line truncation).
 */
class SourceContentSearchServiceTest {
    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    // --- US4: clamp/bounds on the request type ---

    @Test
    void requestClampsBoundsToCeilingsAndDefaults() {
        SourceSearchRequest over = new SourceSearchRequest("x", 99999, 99999999, 999, 99999, null, null, null);
        assertThat(over.maxResults()).isEqualTo(SourceSearchRequest.MAX_RESULTS_CEILING);
        assertThat(over.maxResponseSize()).isEqualTo(SourceSearchRequest.MAX_RESPONSE_SIZE_CEILING);
        assertThat(over.maxContextLines()).isEqualTo(SourceSearchRequest.MAX_CONTEXT_LINES_CEILING);
        assertThat(over.maxLineLength()).isEqualTo(SourceSearchRequest.MAX_LINE_LENGTH_CEILING);

        SourceSearchRequest defaults = new SourceSearchRequest("x");
        assertThat(defaults.maxResults()).isEqualTo(SourceSearchRequest.DEFAULT_MAX_RESULTS);
        assertThat(defaults.maxResponseSize()).isEqualTo(SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE);
    }

    // --- US1: core scan ---

    @Test
    void findsLiteralWithExactPathLineColumnAndSnippet() throws IOException {
        write("src/main/webapp/banner.css", ".header {}\n.body {}\n.patient-banner { color: red; }\n.foot {}");
        write("src/main/java/Foo.java", "class Foo {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("patient-banner"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.returned()).isEqualTo(1);
        assertThat(result.hasMore()).isFalse();
        SourceHit hit = result.hits().get(0);
        assertThat(hit.path()).isEqualTo("src/main/webapp/banner.css");
        assertThat(hit.line()).isEqualTo(3);
        assertThat(hit.column()).isEqualTo(2); // ".patient-banner" → '.' at col 1, token at col 2
        assertThat(hit.snippet()).contains(".patient-banner { color: red; }");
        assertThat(hit.snippet()).contains(".body {}"); // context window
        assertThat(result.followupHandles()).containsExactly("src/main/webapp/banner.css:3");
    }

    @Test
    void aLineWithMultipleMatchesProducesExactlyOneHitWithFirstMatchColumn() throws IOException {
        write("src/a.txt", "token here and token again on the same line");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("token"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.hits()).hasSize(1);
        assertThat(result.hits().get(0).column()).isEqualTo(1);
    }

    @Test
    void emptyQueryReturnsNoHitsAndTheStableDiagnostic() throws IOException {
        write("src/a.txt", "anything");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("   "));

        assertThat(result.hits()).isEmpty();
        assertThat(result.total()).isZero();
        assertThat(result.diagnostics()).hasSize(1);
        assertThat(result.diagnostics().get(0).code()).isEqualTo(SourceDiagnosticCodes.EMPTY_QUERY);
        assertThat(result.diagnostics().get(0).producer()).isEqualTo(SourceDiagnosticCodes.PRODUCER);
        assertThat(result.diagnostics().get(0).recommendedAction()).isNotBlank();
    }

    @Test
    void resultsAreDeterministicallyOrderedByPathThenLineAndStableAcrossRuns() throws IOException {
        write("src/z.txt", "no match\ntoken zlast\ntoken zfirst");
        write("src/a.txt", "token afirst");
        write("src/m.txt", "token mfirst");

        SourceSearchResult first = service.search(projectRoot, new SourceSearchRequest("token"));
        SourceSearchResult second = service.search(projectRoot, new SourceSearchRequest("token"));

        assertThat(first.followupHandles()).containsExactly(
                "src/a.txt:1", "src/m.txt:1", "src/z.txt:2", "src/z.txt:3");
        assertThat(second.followupHandles()).isEqualTo(first.followupHandles());
        assertThat(second.hits()).isEqualTo(first.hits());
    }

    // --- US3: scope reuse of 104 excludes + secret-skip + binary ---

    @Test
    void neverReturnsContentFromDefaultExcludedDirsOrSecretFiles() throws IOException {
        write("src/main/Real.java", "literal TOKEN42 here");
        write(".effective-retrieval/index-manifest.json", "{\"x\":\"TOKEN42\"}");
        write("target/generated/Foo.java", "TOKEN42");
        write("node_modules/pkg/index.js", "TOKEN42");
        write(".git/COMMIT_EDITMSG", "TOKEN42");
        write(".claude/worktrees/stale/src/main/Real.java", "shadow TOKEN42 copy");
        write("config/db.secret.properties", "password=TOKEN42");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("TOKEN42"));

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.hits()).extracting(SourceHit::path).containsExactly("src/main/Real.java");
    }

    @Test
    void neverReturnsLexicalHitsFromTheClaudeCodeWorktreeShadowTree() throws IOException {
        // Regression (2026-06-12): dogfooding ER on its own repo showed the lexical source scan walked the
        // gitignored Claude Code worktree dir, returning STALE SHADOW COPIES of the source — while the graph
        // indexer (Maven-module-scoped) correctly skipped them. ".claude/**" now joins the shared
        // GeneratedDirExcludes set so the lexical scan and the indexer agree on the selected file set.
        write("src/main/java/Coordinator.java", "class Coordinator { /* SHADOWTOKEN */ }");
        write(".claude/worktrees/amazing-bassi/src/main/java/Coordinator.java",
                "class Coordinator { /* SHADOWTOKEN stale copy */ }");
        write(".claude/settings.local.json", "{\"k\":\"SHADOWTOKEN\"}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("SHADOWTOKEN"));

        assertThat(result.hits()).extracting(SourceHit::path)
                .containsExactly("src/main/java/Coordinator.java");
    }

    @Test
    void skipsBinaryFilesContainingTheLiteralBytes() throws IOException {
        write("src/Real.txt", "TOKEN");
        Files.createDirectories(projectRoot.resolve("bin"));
        Files.write(projectRoot.resolve("bin/blob.bin"), new byte[] {'T', 'O', 'K', 'E', 'N', 0x00, '!'});

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("TOKEN"));

        assertThat(result.hits()).extracting(SourceHit::path).containsExactly("src/Real.txt");
    }

    @Test
    void explicitProfileMakesSelectionAuthoritativeJustLikeTheIndexer() throws IOException {
        // An explicit exclude disables the defaults (GeneratedDirExcludes.defaultsActive==false), so the
        // scan honors exactly the operator's profile — re-including a path the defaults would have excluded.
        write("retrieval-profile.yml", "exclude:\n  - \"src/skip/**\"\n");
        write("src/keep/A.java", "find ME here");
        write("src/skip/B.java", "find ME too");
        write("target/included-now/C.java", "find ME also"); // defaults disabled → target/ now scanned

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("find ME"));

        assertThat(result.hits()).extracting(SourceHit::path)
                .containsExactly("src/keep/A.java", "target/included-now/C.java");
        // sanity: the shared default set is the source of truth both surfaces use
        assertThat(GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES).contains("target/**");
    }

    // --- US4: bounds + narrowing ---

    @Test
    void resultCapReturnsCapManyInOrderWithTrueTotalAndHasMore() throws IOException {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 120; i++) {
            body.append("needle line ").append(i).append('\n');
        }
        write("src/big.txt", body.toString());

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.total()).isEqualTo(120);
        assertThat(result.returned()).isEqualTo(SourceSearchRequest.DEFAULT_MAX_RESULTS);
        assertThat(result.hits()).hasSize(SourceSearchRequest.DEFAULT_MAX_RESULTS);
        assertThat(result.hasMore()).isTrue();
        assertThat(result.hits().get(0).line()).isEqualTo(1); // first lines kept (ordered)
    }

    @Test
    void responseSizeBudgetTrimsReturnedButNotTotal() throws IOException {
        String longLine = "needle " + "x".repeat(150);
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            body.append(longLine).append('\n');
        }
        write("src/big.txt", body.toString());

        // Tiny response budget forces a trim well below maxResults (40 matches).
        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 600, 0, 200, null, null, null));

        assertThat(result.total()).isEqualTo(40); // total is the TRUE count, unaffected by the trim
        assertThat(result.returned()).isLessThan(40);
        assertThat(result.returned()).isGreaterThanOrEqualTo(1);
        assertThat(result.hasMore()).isTrue();
    }

    @Test
    void narrowingByPrefixGlobAndExtensionRestrictsScopeAndTotal() throws IOException {
        write("src/keep/A.css", "needle in css");
        write("src/keep/B.java", "needle in java");
        write("other/C.css", "needle elsewhere");

        SourceSearchResult byPrefix = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, "src/keep/", null, null));
        assertThat(byPrefix.hits()).extracting(SourceHit::path)
                .containsExactly("src/keep/A.css", "src/keep/B.java");
        assertThat(byPrefix.total()).isEqualTo(2);

        SourceSearchResult byExt = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, null, null, "css"));
        assertThat(byExt.hits()).extracting(SourceHit::path)
                .containsExactly("other/C.css", "src/keep/A.css");

        SourceSearchResult byGlob = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, null, "src/keep/**", null));
        assertThat(byGlob.hits()).extracting(SourceHit::path)
                .containsExactly("src/keep/A.css", "src/keep/B.java");
    }

    @Test
    void narrowingThatMatchesNoFilesReturnsScopeEmpty() throws IOException {
        write("src/a.txt", "needle");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, "does/not/exist/", null, null));

        assertThat(result.hits()).isEmpty();
        assertThat(result.diagnostics()).extracting(d -> d.code())
                .containsExactly(SourceDiagnosticCodes.SCOPE_EMPTY);
    }

    @Test
    void longSnippetLineIsTruncatedWithMarker() throws IOException {
        write("src/long.txt", "needle " + "y".repeat(500));

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 0, 50, null, null, null));

        String snippet = result.hits().get(0).snippet();
        assertThat(snippet).endsWith("…");
        assertThat(snippet.length()).isLessThanOrEqualTo(51); // 50 + marker
    }

    @Test
    void scopeEmptyDiagnosticNamesTheNarrowingThatMatchedNothing() throws IOException {
        write("src/a.txt", "needle");

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 2, 200, null, "no/match/**", "zzz"));

        assertThat(result.hits()).isEmpty();
        assertThat(result.diagnostics()).hasSize(1);
        var diagnostic = result.diagnostics().get(0);
        assertThat(diagnostic.code()).isEqualTo(SourceDiagnosticCodes.SCOPE_EMPTY);
        assertThat(diagnostic.severity().name()).isEqualTo("INFO");
        assertThat(String.valueOf(diagnostic.details().get("extension"))).isEqualTo("zzz");
        assertThat(String.valueOf(diagnostic.details().get("pathGlob"))).isEqualTo("no/match/**");
    }

    @Test
    void multipleHitsInOneFileAreOrderedByLineAndHaveMatchingHandles() throws IOException {
        write("src/multi.txt", "needle one\nother\nneedle three\nneedle four");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::line).containsExactly(1, 3, 4);
        assertThat(result.total()).isEqualTo(3);
        assertThat(result.returned()).isEqualTo(3);
        assertThat(result.followupHandles()).containsExactly(
                "src/multi.txt:1", "src/multi.txt:3", "src/multi.txt:4");
        // every returned hit has a corresponding handle
        assertThat(result.followupHandles())
                .containsExactlyElementsOf(result.hits().stream().map(SourceHit::handle).toList());
    }

    @Test
    void columnIsOneBasedIndexOfTheFirstMatchOnTheLine() throws IOException {
        write("src/col.txt", "....needle at column five");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits().get(0).column()).isEqualTo(5);
    }

    @Test
    void truncatedSnippetLineKeepsExactlyMaxLineLengthCharsBeforeTheMarker() throws IOException {
        write("src/trunc.txt", "needle " + "q".repeat(300));

        SourceSearchResult result = service.search(projectRoot,
                new SourceSearchRequest("needle", 50, 65536, 0, 100, null, null, null));

        String snippet = result.hits().get(0).snippet();
        assertThat(snippet).hasSize(101); // 100 chars + the single-char marker
        assertThat(snippet.charAt(100)).isEqualTo('…');
        assertThat(snippet.substring(0, 100)).doesNotContain("…");
    }

    @Test
    void hitsAcrossManyFilesAreGloballyOrderedByPath() throws IOException {
        write("zeta/last.txt", "needle");
        write("alpha/first.txt", "needle");
        write("mid/middle.txt", "needle");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("needle"));

        assertThat(result.hits()).extracting(SourceHit::path)
                .containsExactly("alpha/first.txt", "mid/middle.txt", "zeta/last.txt");
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
