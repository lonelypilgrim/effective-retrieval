package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 396 — the PROOF that feature 395's moved golden moved for exactly this feature's reasons.
 *
 * <p>{@code PacketPromptNoOpTest.everyIdentityGoldenIsByteIdenticalToThePreFeatureHead} pins seventeen
 * packets by SHA-256, and feature 396 moves <b>one</b> of them: {@code explicit-intent-modify}, the only
 * case in that set with {@code intent = modify} and more than one method resource. A pinned contract is
 * never waived and its baseline is never re-taken to make it agree — the move has to be
 * <b>demonstrated</b> to be the declared delta and nothing else (features 384, 389, 392 and 395 each
 * did this for {@code ServeStdoutPurityIT}).
 *
 * <p>This test states the delta structurally, so a future change that moves the same golden for a
 * DIFFERENT reason fails here rather than being absorbed by a re-taken hash.
 */
class PacketChangeSurfaceGoldenDeltaTest {

    private static final String GOLDEN = "explicit-intent-modify";
    /** The pre-396 hash, from `specs/395-packet-prompt-ceiling/measurement/head-goldens.tsv`. */
    private static final String PRE_396_SHA256 =
            "e341655521144e45f725d085574fcbaca6534583a6ff23926fbd638fba420dc8";

    private static PacketPromptGoldens.Case theCase() {
        return PacketPromptGoldens.cases().stream()
                .filter(c -> GOLDEN.equals(c.name())).findFirst().orElseThrow();
    }

    private static JsonNode packet(Path root) throws IOException {
        return ResponseJson.mapper().readTree(PacketPromptGoldens.serialize(theCase(), root));
    }

    private static List<String> surfaceCarriers(JsonNode packet) {
        List<String> out = new ArrayList<>();
        for (JsonNode resource : packet.path("rankedResources")) {
            if (resource.has("changeSurface") && !resource.get("changeSurface").isNull()) {
                out.add(resource.path("artifactId").asText());
            }
        }
        return out;
    }

    @Test
    void theOnlyMovedGoldenIsTheOneModifyPacketWithSeveralMethodResources(@TempDir Path work)
            throws IOException {
        // Every OTHER identity golden is still byte-identical — that is asserted by
        // PacketPromptNoOpTest itself, which is green on all sixteen. This test names the exception.
        Path root = work.resolve("moved");
        Files.createDirectories(root);
        String json = PacketPromptGoldens.serialize(theCase(), root);
        assertThat(PacketPromptGoldens.sha256(json))
                .as("this feature moves this golden, deliberately")
                .isNotEqualTo(PRE_396_SHA256);
    }

    @Test
    void thePacketNowCarriesExactlyOneChangeSurfaceAndItIsRankOne(@TempDir Path work)
            throws IOException {
        Path root = work.resolve("one");
        Files.createDirectories(root);
        JsonNode packet = packet(root);

        assertThat(packet.has("rankedResources")).isTrue();
        List<String> carriers = surfaceCarriers(packet);
        assertThat(carriers).as("delta (a): exactly one embed").hasSize(1);
        assertThat(carriers.get(0))
                .isEqualTo(packet.path("rankedResources").get(0).path("artifactId").asText());
    }

    @Test
    void thePacketDisclosesWhatItDidNotEmbedWithATypedCount(@TempDir Path work) throws IOException {
        Path root = work.resolve("note");
        Files.createDirectories(root);
        JsonNode packet = packet(root);

        JsonNode note = null;
        for (JsonNode candidate : packet.path("diagnostics")) {
            if ("related.change_surface_omitted".equals(candidate.path("code").asText())) {
                note = candidate;
            }
        }
        assertThat(note).as("delta (b): the omission note").isNotNull();
        assertThat(note.has("omittedSurfaces")).as("the count is present, not merely readable as 0")
                .isTrue();
        assertThat(note.get("omittedSurfaces").isInt()).isTrue();
        assertThat(note.get("omittedSurfaces").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(note.path("message").asText()).contains("assemble_fix_context");
    }

    @Test
    void nothingOUTSIDETheDeclaredDeltaMoved(@TempDir Path work) throws IOException {
        // An ENUMERATED leaf diff against the pre-396 bytes, captured on a scratch worktree at the
        // merge base and verified to hash to head-goldens.tsv's pinned value. The first version of this
        // test asserted `rankedResources.size() >= 3` and `prompt.isNotEmpty()`, which stays green if a
        // score, a summary, a path or an evidence record moves — the diff gate called it "not a proof"
        // and it was right: an enumeration that cannot fail is not an enumeration.
        Path root = work.resolve("delta");
        Files.createDirectories(root);
        JsonNode before = preChangeGolden();
        JsonNode after = ResponseJson.mapper()
                .readTree(PacketPromptGoldens.serialize(theCase(), root));

        Map<String, String> beforeLeaves = leaves(before);
        Map<String, String> afterLeaves = leaves(after);

        List<String> removed = beforeLeaves.keySet().stream()
                .filter(k -> !afterLeaves.containsKey(k)).sorted().toList();
        List<String> added = afterLeaves.keySet().stream()
                .filter(k -> !beforeLeaves.containsKey(k)).sorted().toList();
        List<String> changed = beforeLeaves.keySet().stream()
                .filter(afterLeaves::containsKey)
                .filter(k -> !beforeLeaves.get(k).equals(afterLeaves.get(k)))
                .sorted().toList();

        assertThat(removed)
                .as("delta (a): every removed leaf is under a below-rank-1 changeSurface, and nothing "
                        + "else was removed")
                .isNotEmpty()
                .allSatisfy(path -> assertThat(path)
                        .matches("/rankedResources\\[[1-9][0-9]*\\]/changeSurface(/.*)?"));

        assertThat(added)
                .as("delta (b) (498: the explicit nulls are gone): nothing else was added")
                .allSatisfy(path -> assertThat(path)
                        .matches("/rankedResources\\[[1-9][0-9]*\\]/changeSurface"
                                + "|/diagnostics\\[0\\]/(code|severity|message|omittedSurfaces)"));
        assertThat(added).contains("/diagnostics[0]/omittedSurfaces");
        // EXACTLY the note's four leaves — an index-agnostic pattern would have admitted a second,
        // unrelated new diagnostic into the "declared delta" without anyone noticing.
        assertThat(added.stream().filter(path -> path.startsWith("/diagnostics")).toList())
                .containsExactly("/diagnostics[0]/code", "/diagnostics[0]/message",
                        "/diagnostics[0]/omittedSurfaces", "/diagnostics[0]/severity");

        assertThat(changed)
                .as("ZERO changed leaves — no resource, path, evidence record, score or prompt byte "
                        + "moved. This is the assertion the weak version could not make.")
                .isEmpty();
    }

    /** Every scalar leaf of the document, keyed by its JSON path. */
    private static Map<String, String> leaves(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        walk(node, "", out);
        return out;
    }

    private static void walk(JsonNode node, String path, Map<String, String> out) {
        if (node.isObject()) {
            node.fieldNames().forEachRemaining(name -> walk(node.get(name), path + "/" + name, out));
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                walk(node.get(i), path + "[" + i + "]", out);
            }
        } else {
            out.put(path, node.toString());
        }
    }

    private static JsonNode preChangeGolden() {
        try (InputStream in = PacketChangeSurfaceGoldenDeltaTest.class.getClassLoader()
                .getResourceAsStream("packet396-explicit-intent-modify-pre.json")) {
            assertThat(in).as("the merge-base golden capture must be on the classpath").isNotNull();
            byte[] bytes = in.readAllBytes();
            assertThat(sha256(bytes))
                    .as("the capture IS head-goldens.tsv's pinned pre-396 packet, so this diff is "
                            + "against the tree that oracle describes and not against a re-derivation")
                    .isEqualTo(PRE_396_SHA256);
            // Feature 498 (plan D7): the hash above is checked on the RAW historical bytes; the diff below
            // then runs against those bytes moved by exactly 498's enumerated wire delta, so 396's delta is
            // still the only thing this test admits.
            return ResponseJson.mapper().readTree(io.effective.retrieval.core.runtime.context.Packet498Projection
                    .apply(new String(bytes, StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("could not read the merge-base golden", ex);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest(bytes)) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
