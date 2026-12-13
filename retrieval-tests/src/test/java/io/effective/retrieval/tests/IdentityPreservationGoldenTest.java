package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T014, later T055/T057/T058) — the emission-identity gate.
 *
 * <p>Feature 347 changes WHERE the search-index identity text is built (extraction → index write),
 * WHEN run state is released, and HOW a source path is shared across a file's evidence records. It
 * changes nothing about WHAT is emitted, and this test is what makes that claim falsifiable: the
 * goldens under {@code fixtures/347-identity/} were captured from the tree BEFORE any of those
 * changes, so a post-change run that differs by one token fails here rather than at corpus scale.
 *
 * <p>Regenerate deliberately with {@code -Der347.regenerate=true}, which is not something to reach
 * for when this fails: a golden regenerated to make a red test green is a golden that has stopped
 * asserting anything.
 */
class IdentityPreservationGoldenTest {

    private static final Path GOLDEN_DIR =
            Path.of("src/test/resources/fixtures/347-identity");

    @TempDir
    Path projectRoot;

    @Test
    void storedIdentityTextIsUnchangedFromThePreChangeGolden() throws IOException {
        IdentityGoldenFixture.write(projectRoot);
        IdentityGoldenFixture.index(projectRoot);

        TreeMap<String, String> actual = IdentityGoldenFixture.storedIdentityText(projectRoot);
        String rendered = actual.entrySet().stream()
                .map(entry -> entry.getKey() + "\t" + entry.getValue())
                .collect(Collectors.joining("\n")) + "\n";

        Path golden = GOLDEN_DIR.resolve("identity-text.tsv");
        if (regenerate()) {
            Files.createDirectories(GOLDEN_DIR);
            Files.writeString(golden, rendered);
        }
        String expected = Files.readString(golden, StandardCharsets.UTF_8);

        // Compare per artifact so a failure names the artifact, not a 200-line blob.
        Map<String, String> expectedById = parse(expected);
        assertThat(actual.keySet())
                .as("artifact ids in the search index (FR-020: deferring the flatten must not add or "
                        + "drop a document)")
                .containsExactlyInAnyOrderElementsOf(expectedById.keySet());
        for (Map.Entry<String, String> entry : expectedById.entrySet()) {
            assertThat(actual.get(entry.getKey()))
                    .as("stored searchableText for %s — token for token, in order (FR-020/FR-022/FR-023)",
                            entry.getKey())
                    .isEqualTo(entry.getValue());
        }
    }

    @Test
    void snapshotContentIsUnchangedFromThePreChangeGolden() throws IOException {
        IdentityGoldenFixture.write(projectRoot);
        IdentityGoldenFixture.index(projectRoot);

        String normalised = IdentityGoldenFixture.normalisedSnapshot(projectRoot);
        String digest = IdentityGoldenFixture.sha256(normalised);

        Path golden = GOLDEN_DIR.resolve("snapshot.sha256");
        Path body = GOLDEN_DIR.resolve("snapshot.normalised.json");
        if (regenerate()) {
            Files.createDirectories(GOLDEN_DIR);
            Files.writeString(golden, digest + "\n");
            Files.writeString(body, normalised);
        }

        // The body is committed alongside the digest so a failure is diffable rather than "a hash
        // changed"; the digest is what the assertion turns on.
        assertThat(digest)
                .as("SHA-256 of the graph snapshot with per-run generation ids normalised (SC-006a). "
                        + "Raw snapshot bytes are NOT stable even between two identical runs — the "
                        + "generation ids are fresh UUIDs — so normalisation is part of the oracle, "
                        + "not a weakening of it. Diff %s to see what moved.", body)
                .isEqualTo(Files.readString(golden, StandardCharsets.UTF_8).trim());
    }

    @Test
    void rankedResultsAreUnchangedFromThePreChangeGolden() throws IOException {
        IdentityGoldenFixture.write(projectRoot);
        IdentityGoldenFixture.index(projectRoot);

        List<String> ranked = IdentityGoldenFixture.rankedIds(projectRoot);
        Path golden = GOLDEN_DIR.resolve("ranked-results.txt");
        if (regenerate()) {
            Files.createDirectories(GOLDEN_DIR);
            Files.writeString(golden, String.join("\n", ranked) + "\n");
        }

        assertThat(ranked)
                .as("result ids in RANK ORDER for the fixed query set (SC-006b) — identity text feeds "
                        + "BM25 scoring, so a flatten that differs in token order shows up here even "
                        + "when the token SET is unchanged")
                .containsExactlyElementsOf(
                        Files.readAllLines(golden, StandardCharsets.UTF_8).stream()
                                .filter(line -> !line.isBlank())
                                .toList());
    }

    private static Map<String, String> parse(String rendered) {
        return rendered.lines()
                .filter(line -> !line.isBlank())
                .map(line -> line.split("\t", 2))
                .collect(Collectors.toMap(parts -> parts[0], parts -> parts.length > 1 ? parts[1] : "",
                        (a, b) -> a, TreeMap::new));
    }

    private static boolean regenerate() {
        return Boolean.getBoolean("er347.regenerate");
    }
}
