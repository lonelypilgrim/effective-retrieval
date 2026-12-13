package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 495 (T009; SC-001, plan D3): on a warm, unchanged workspace a served {@code search_artifacts} or
 * {@code get_artifact} still CALLS the manifest load and the generation read exactly as often as 450/451 pinned
 * (the file is read every time), but performs no JSON bind and no generation parse -- the memo answers from the
 * identical bytes. After a same-length, same-generation rewrite the next served read binds again and the store
 * returns the new content. Counted with JFR on the serving thread, through the real MCP path.
 */
@Isolated("JFR method tracing is JVM-wide; the thread filter is the attribution, isolation keeps it quiet")
class ManifestMemoServingCountTest {

    private static final String STORE = "io.effective.retrieval.core.runtime.index.IndexingManifestStore";

    /** The two counted calls (pinned by ServingVerificationCountTest) and the two bodies the memo skips. */
    private static final Map<String, String> METHODS = methods();

    /** Per-call manifestLoad and generationRead, from ServingVerificationCountTest's pins. */
    private static final Map<String, long[]> CALL_PINS = Map.of(
            "get_artifact", new long[] {1, 2},
            // Feature 533: search_artifacts' per-call status() read adds one memoized manifest load (2 -> 3).
            "search_artifacts", new long[] {3, 2});

    private static final int CALLS = 10;

    private static final Pattern COMPLETED_AT = Pattern.compile("\"completedAt\"\\s*:\\s*\"(\\d)");

    @TempDir
    static Path dir;

    private static McpToolGateway gateway;

    private static Path root;

    private static Map<String, String> methods() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("manifestLoad", STORE + "::load");
        m.put("generationRead", STORE + "::generationId");
        m.put("bind", STORE + "::bind");
        m.put("parse", STORE + "::parseGenerationId");
        return m;
    }

    @BeforeAll
    static void serve() throws Exception {
        root = dir.resolve("corpus");
        ServingVerificationHarness.corpus(root, 60);
        gateway = ServingVerificationHarness.indexedGateway(root);
        for (int warm = 0; warm < 2; warm++) {
            for (String[] call : ServingVerificationHarness.CALLS) {
                ServingVerificationHarness.call(gateway, call[0], call[1]);
            }
        }
    }

    private static String[] call(String tool) {
        return ServingVerificationHarness.CALLS.stream().filter(c -> c[0].equals(tool)).findFirst().orElseThrow();
    }

    private static Map<String, Long> countOver(int calls, String tool) throws Exception {
        String[] call = call(tool);
        return ServingVerificationHarness.count(dir, false, METHODS, () -> {
            for (int i = 0; i < calls; i++) {
                JsonNode out = ServingVerificationHarness.call(gateway, call[0], call[1]);
                assertThat(out.has("error")).as(tool + " failed: " + out).isFalse();
            }
        });
    }

    @Test
    void warmServedReadsReadTheManifestAsPinnedButNeverBindOrParseIt() throws Exception {
        // A zero count is evidence only if the traced methods exist under those names: otherwise JFR's filter
        // matches nothing and every count is vacuously 0 (found at RED, where this test passed on the old store).
        assertThat(IndexingManifestStore.class.getDeclaredMethod("bind", byte[].class, Path.class)).isNotNull();
        assertThat(IndexingManifestStore.class.getDeclaredMethod("parseGenerationId", byte[].class, Path.class))
                .isNotNull();
        for (Map.Entry<String, long[]> pin : CALL_PINS.entrySet()) {
            // Prime first: another test in this class restores the manifest's bytes in its finally block, and the
            // first read of restored bytes rightly binds once (seen when the rewrite test ran first).
            ServingVerificationHarness.call(gateway, call(pin.getKey())[0], call(pin.getKey())[1]);
            Map<String, Long> counts = countOver(CALLS, pin.getKey());
            System.out.println("495 warm counts " + pin.getKey() + " x" + CALLS + " " + counts);
            Map<String, Long> expected = new LinkedHashMap<>();
            expected.put("manifestLoad", CALLS * pin.getValue()[0]);
            expected.put("generationRead", CALLS * pin.getValue()[1]);
            expected.put("bind", 0L);
            expected.put("parse", 0L);
            assertThat(counts).as(pin.getKey()).isEqualTo(expected);
        }
    }

    @Test
    void aSameLengthSameGenerationRewriteIsBoundAgainOnTheNextServedRead() throws Exception {
        Path manifest = IndexingCoordinator.manifestPath(root);
        IndexingManifestStore store = new IndexingManifestStore();
        String before = store.load(manifest).orElseThrow().completedAt();
        String generation = store.generationId(manifest);
        byte[] original = Files.readAllBytes(manifest);
        byte[] flipped = flipCompletedAt(original);
        try {
            Path tmp = Files.createTempFile(manifest.getParent(), "495", ".tmp");
            Files.write(tmp, flipped);
            Files.move(tmp, manifest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

            Map<String, Long> next = countOver(1, "get_artifact");
            Map<String, Long> after = countOver(1, "get_artifact");

            assertThat(next.get("bind")).as("the first served read after the rewrite binds the new bytes")
                    .isGreaterThanOrEqualTo(1L);
            assertThat(next.get("parse")).as("and parses the new generation").isGreaterThanOrEqualTo(1L);
            assertThat(after.get("bind")).as("then the new bytes are memoized").isZero();
            assertThat(after.get("parse")).isZero();
            String now = store.load(manifest).orElseThrow().completedAt();
            assertThat(now).isNotEqualTo(before).hasSameSizeAs(before);
            assertThat(store.generationId(manifest)).isEqualTo(generation);
        } finally {
            Path tmp = Files.createTempFile(manifest.getParent(), "495", ".tmp");
            Files.write(tmp, original);
            Files.move(tmp, manifest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * T001's served half: the status payload serves {@code diagnosticCount} = the manifest's diagnostics plus
     * overlays, so a replacement that adds one INFO diagnostic must move the SERVED count by exactly one, and
     * restoring the bytes must move it back -- the memo never serves the earlier manifest to a client.
     */
    @Test
    void aReplacedManifestIsWhatTheNextServedStatusReports() throws Exception {
        Path manifest = IndexingCoordinator.manifestPath(root);
        byte[] original = Files.readAllBytes(manifest);
        ObjectMapper json = new ObjectMapper();
        ObjectNode tree = (ObjectNode) json.readTree(original);
        String generation = tree.path("generationId").textValue();
        tree.withArray("diagnostics").add(json.readTree("""
                {"code":"fixture.memo_probe","severity":"INFO","message":"495 served replacement probe",
                 "affectedArtifactIds":[],"evidence":[],"recommendedAction":"none",
                 "generationId":"%s","producer":"fixture","details":{"nested":[{"k":1}]}}
                """.formatted(generation)));
        long before = servedDiagnosticCount();
        try {
            replace(manifest, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(tree));
            assertThat(servedDiagnosticCount()).isEqualTo(before + 1);
            assertThat(servedDiagnosticCount()).as("and stays so while unchanged").isEqualTo(before + 1);
        } finally {
            replace(manifest, original);
        }
        assertThat(servedDiagnosticCount()).as("restored bytes are served again").isEqualTo(before);
    }

    private static long servedDiagnosticCount() throws Exception {
        JsonNode status = ServingVerificationHarness.call(gateway, "manage_project_index", "{\"action\":\"inspect\"}");
        assertThat(status.path("state").textValue()).as("inspect: " + status).isEqualTo("SUCCEEDED");
        return status.path("diagnosticCount").asLong(-1);
    }

    private static void replace(Path manifest, byte[] bytes) throws Exception {
        Path tmp = Files.createTempFile(manifest.getParent(), "495", ".tmp");
        Files.write(tmp, bytes);
        Files.move(tmp, manifest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static byte[] flipCompletedAt(byte[] json) {
        String text = new String(json, StandardCharsets.UTF_8);
        Matcher m = COMPLETED_AT.matcher(text);
        assertThat(m.find()).as("manifest has a completedAt").isTrue();
        char other = m.group(1).charAt(0) == '1' ? '2' : '1';
        byte[] out = (text.substring(0, m.start(1)) + other + text.substring(m.end(1))).getBytes(StandardCharsets.UTF_8);
        assertThat(out).hasSameSizeAs(json).isNotEqualTo(json);
        return out;
    }
}
