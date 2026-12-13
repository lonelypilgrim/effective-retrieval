package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PacketPromptBounds;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 395 (ROADMAP #297) — contract C7: every packet this feature does not refuse is byte-identical
 * to the one the pre-feature head served.
 *
 * <p>The goldens were captured by {@link PacketPromptGoldens#main} on a tree with zero {@code src/main}
 * modification, and that capture refuses to run on a tree that already refuses — so these hashes cannot
 * have been rewritten into post-feature observations.
 *
 * <p><b>The file carries two kinds and both are asserted.</b> {@code identity} rows must hash the same;
 * {@code refused} rows must NOT, and must be refusals. A suite that only checked identity would be
 * equally green on a build where the ceiling never fires.
 */
class PacketPromptNoOpTest {

    @TempDir
    Path work;

    private static final Path GOLDENS =
            Path.of("src/test/resources/public-inputs/head-goldens.tsv");

    record Golden(String name, String kind, int bytes, int resources, String sha256) {
    }

    /**
     * The ONE identity golden feature 396 (ROADMAP #301) moves, and the hash it moved to.
     *
     * <p>{@code explicit-intent-modify} is the only case in this suite with {@code intent = modify} and
     * more than one method resource, so it is the only one the rank-1 {@code changeSurface} rule can
     * reach. {@code head-goldens.tsv} is feature 395's record of ITS pre-feature head and is left
     * untouched — re-writing a row there would make that file's own header sentence false — so the
     * exception is stated here, beside the assertion, with both hashes and the proof named.
     *
     * <p>The move is DEMONSTRATED, not waived: {@code PacketChangeSurfaceGoldenDeltaTest} asserts the
     * new packet carries exactly one change surface, that it is rank 1's, that the omission note is
     * present with a typed count, and that nothing outside that delta moved. If this golden moves
     * AGAIN, or if any other identity golden moves at all, this test fails.
     */
    private static final String MOVED_BY_396 = "explicit-intent-modify";
    private static final String MOVED_BY_396_SHA256 =
            "8abe4b24fc228d86476302440e13b6dc7a223f63c8c9b19f6ca8e2c437f48b33";

    /**
     * Feature 498 (plan D7) — where the pre-498 bytes of an identity golden are stored. A hash cannot be
     * projected, so the chain is explicit: stored bytes → their sha256 IS the historical hash (395's row, or
     * 396's moved hash) → 498's enumerated projection of them IS today's packet.
     */
    static final Path PRE498 = Path.of("src/test/resources/498/pre498-packet-prompt");

    /** Reads one stored pre-498 packet, failing BEFORE any projection if it is missing or not the oracle. */
    static String verifiedPre498(Path store, Golden g) throws IOException {
        Path f = store.resolve(g.name() + ".json");
        assertThat(Files.isRegularFile(f)).as("pre-498 capture of `%s` is stored", g.name()).isTrue();
        String stored = Files.readString(f, java.nio.charset.StandardCharsets.UTF_8);
        assertThat(PacketPromptGoldens.sha256(stored))
                .as("the stored pre-498 `%s` hashes to its historical value, so it IS that oracle", g.name())
                .isEqualTo(historicalSha256(g));
        return stored;
    }

    @Test
    void everyIdentityGoldenIsThePreFeatureHeadMovedOnlyBy498sDelta() throws IOException {
        List<String> asserted = new ArrayList<>();
        Map<String, PacketPromptGoldens.Case> byName = casesByName();
        int i = 0;
        boolean sawTheMovedOne = false;
        for (Golden g : goldens()) {
            if (!"identity".equals(g.kind())) {
                continue;
            }
            Path root = work.resolve("identity-" + (i++));
            Files.createDirectories(root);
            String json = PacketPromptGoldens.serialize(byName.get(g.name()), root);
            String stored = verifiedPre498(PRE498, g);
            sawTheMovedOne |= MOVED_BY_396.equals(g.name());
            assertThat(json)
                    .as("golden `%s` (%d bytes at the pre-feature head) is unchanged but for 498's enumerated "
                            + "wire delta", g.name(), g.bytes())
                    .isEqualTo(io.effective.retrieval.core.runtime.context.Packet498Projection.apply(stored));
            asserted.add(g.name());
            if ("source-snippets-on".equals(g.name())) {
                assertThat(json).as("RC-002 witness: a requested (here empty) snippet is still served").contains("\"snippet\":\"\"");
            }
        }
        assertThat(asserted).hasSizeGreaterThanOrEqualTo(10);
        assertThat(sawTheMovedOne)
                .as("the 396 exception names a golden that is still in the suite; if this fails the "
                        + "exception is dead code pretending to be a contract")
                .isTrue();
    }

    @Test
    void aMissingOrTamperedPre498CaptureFailsOnTheHashBeforeAnyProjection(@TempDir Path store)
            throws IOException {
        Golden g = goldens().stream().filter(x -> "identity".equals(x.kind())).findFirst().orElseThrow();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> verifiedPre498(store, g))
                .isInstanceOf(AssertionError.class).hasMessageContaining("is stored");
        String real = Files.readString(PRE498.resolve(g.name() + ".json"));
        Files.writeString(store.resolve(g.name() + ".json"), real.replaceFirst("\"prompt\":\"", "\"prompt\":\"x"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> verifiedPre498(store, g))
                .isInstanceOf(AssertionError.class).hasMessageContaining("hashes to its historical value");
        Files.writeString(store.resolve(g.name() + ".json"), real);
        assertThat(verifiedPre498(store, g)).isEqualTo(real);
    }

    @Test
    void everyRefusedGoldenChangedAndIsNowARefusal() throws IOException {
        Map<String, PacketPromptGoldens.Case> byName = casesByName();
        List<String> asserted = new ArrayList<>();
        int i = 0;
        for (Golden g : goldens()) {
            if (!"refused".equals(g.kind())) {
                continue;
            }
            Path root = work.resolve("refused-" + (i++));
            Files.createDirectories(root);
            String json = PacketPromptGoldens.serialize(byName.get(g.name()), root);
            assertThat(PacketPromptGoldens.sha256(json))
                    .as("golden `%s` was served at the head (%d bytes) and must not be served now",
                            g.name(), g.bytes())
                    .isNotEqualTo(g.sha256());
            assertThat(json).contains("related.prompt_ceiling_exceeded");
            assertThat(json.length())
                    .as("`%s` was %d bytes at the head and the refusal must be far smaller",
                            g.name(), g.bytes())
                    .isLessThan(g.bytes() / 10);
            asserted.add(g.name());
        }
        assertThat(asserted).hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    void everyGoldenRowHasAnAssertion() throws IOException {
        // The set of NAMES, not the count: a golden file that gained a row and a test that silently
        // skipped it would agree on the count for one release and then diverge invisibly.
        assertThat(casesByName().keySet())
                .as("PacketPromptGoldens.cases() and head-goldens.tsv must describe the same set")
                .isEqualTo(goldens().stream().map(Golden::name)
                        .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new)));
    }

    @Test
    void noIdentityGoldenCouldStraddleTheDecidedCeiling() throws IOException {
        // The invariant that makes these goldens valid: they were captured before the ceiling had a
        // value, so every identity prompt is at or below the SMALLEST candidate the rule could have
        // chosen. Asserted about the committed file rather than trusted from the capture.
        assertThat(PacketPromptGoldens.IDENTITY_MAX_CODE_POINTS)
                .as("the smallest candidate in SC-005's set")
                .isLessThanOrEqualTo(PacketPromptBounds.CEILING);
        assertThat(PacketPromptGoldens.REFUSED_MIN_CODE_POINTS)
                .as("every refused golden is ABOVE the largest candidate, so it is refused whichever "
                        + "candidate the rule chose — strictly greater, because a prompt of exactly "
                        + "the ceiling is served")
                .isGreaterThan(PacketPromptBounds.CEILING);
    }

    // ---------------------------------------------------------------------------------- helpers

    static Map<String, PacketPromptGoldens.Case> casesByName() {
        Map<String, PacketPromptGoldens.Case> out = new LinkedHashMap<>();
        for (PacketPromptGoldens.Case c : PacketPromptGoldens.cases()) {
            out.put(c.name(), c);
        }
        return out;
    }

    /** The hash a golden carried before feature 498: 396's moved hash for its one row, else 395's. */
    static String historicalSha256(Golden g) {
        return MOVED_BY_396.equals(g.name()) ? MOVED_BY_396_SHA256 : g.sha256();
    }

    static List<Golden> goldens() throws IOException {
        List<Golden> out = new ArrayList<>();
        for (String line : Files.readAllLines(GOLDENS)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t");
            out.add(new Golden(f[0], f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]), f[5]));
        }
        assertThat(out).as("the golden file is present and non-empty").isNotEmpty();
        return out;
    }
}
