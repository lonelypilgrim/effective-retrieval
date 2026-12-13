package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 495: manifest bytes for the memo tests. Every valid manifest starts from the one real indexing wrote
 * ({@link GenerationFixture}), so the memo is judged on real bytes; {@link #rich} adds the shapes a real fixture
 * index does not carry -- diagnostics whose untyped {@code details} nest lists and maps, with nested nulls and a
 * non-sorted insertion order, both at top level and inside a plugin status.
 */
final class ManifestMemoFixtures {

    static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern COMPLETED_AT = Pattern.compile("\"completedAt\"\\s*:\\s*\"(\\d)");

    private ManifestMemoFixtures() {
    }

    /** The manifest real indexing writes for the {@link GenerationFixture} tree under {@code root}. */
    static byte[] indexed(Path root) throws IOException {
        try (var fixture = new GenerationFixture(root)) {
            fixture.coordinator.index(root);
        }
        return Files.readAllBytes(IndexingCoordinator.manifestPath(root));
    }

    /** {@code real} plus one nested-details diagnostic at top level and one inside the first plugin status. */
    static byte[] rich(byte[] real) throws IOException {
        ObjectNode tree = (ObjectNode) JSON.readTree(real);
        String generation = tree.path("generationId").textValue();
        ((ArrayNode) tree.withArray("diagnostics")).add(nestedDiagnostic(generation, "fixture.nested_top"));
        ArrayNode statuses = (ArrayNode) tree.path("pluginStatuses");
        assertThat(statuses.size()).as("the real manifest has a plugin status to extend").isPositive();
        ((ObjectNode) statuses.get(0)).withArray("diagnostics").add(nestedDiagnostic(generation, "fixture.nested_plugin"));
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(tree);
    }

    private static ObjectNode nestedDiagnostic(String generation, String code) throws IOException {
        ObjectNode d = (ObjectNode) JSON.readTree("""
                {"code":"%s","severity":"INFO","message":"nested details fixture",
                 "affectedArtifactIds":["java.class:Alpha"],"evidence":[],"recommendedAction":"none",
                 "generationId":"%s","producer":"integrity-fixture",
                 "details":{"zeta":[{"inner":[1,2,{"deep":null}]},"s"],"alpha":{"m":[null,"x"],"k":{"z":1,"a":2}},
                            "n":7,"f":1.5,"big":12345678901234567890,"empty":{},"none":[]}}
                """.formatted(code, generation));
        return d;
    }

    /** {@code json} with the first digit of {@code completedAt}'s value replaced: same length, same generation. */
    static byte[] flipCompletedAt(byte[] json) {
        String text = new String(json, StandardCharsets.UTF_8);
        Matcher m = COMPLETED_AT.matcher(text);
        assertThat(m.find()).as("manifest has a completedAt starting with a digit").isTrue();
        char digit = m.group(1).charAt(0);
        char other = digit == '1' ? '2' : '1';
        String flipped = text.substring(0, m.start(1)) + other + text.substring(m.end(1));
        byte[] out = flipped.getBytes(StandardCharsets.UTF_8);
        assertThat(out).hasSameSizeAs(json).isNotEqualTo(json);
        return out;
    }

    /** Writes {@code bytes} to {@code target} by an atomic move, the way {@code save} replaces a manifest. */
    static void replaceAtomically(Path target, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), "replace", ".tmp");
        Files.write(tmp, bytes);
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * What one read did: a value (with its serialized bytes, so equality covers order too), absence, or a
     * failure (type, message, cause type).
     */
    record Outcome(String kind, Object value, byte[] serialized, String exception, String message, Class<?> cause) {

        static Outcome of(Callable<?> read) {
            try {
                Object v = read.call();
                if (v instanceof Optional<?> o) {
                    v = o.orElse(null);
                }
                if (v == null) {
                    return new Outcome("absent", null, null, null, null, null);
                }
                return new Outcome("value", v, JSON.writeValueAsBytes(v), null, null, null);
            } catch (Exception ex) {
                return new Outcome("failure", null, null, ex.getClass().getName(), ex.getMessage(),
                        ex.getCause() == null ? null : ex.getCause().getClass());
            }
        }

        /** Asserts this (the memoized store's) outcome equals {@code reference}; I/O causes need only be IOExceptions. */
        void assertMatches(Outcome reference, boolean ioFailure, String step) {
            assertThat(kind).as(step + " kind").isEqualTo(reference.kind);
            assertThat(value).as(step + " value").isEqualTo(reference.value);
            assertThat(Arrays.equals(serialized, reference.serialized)).as(step + " serialized bytes").isTrue();
            assertThat(exception).as(step + " exception").isEqualTo(reference.exception);
            assertThat(message).as(step + " message").isEqualTo(reference.message);
            if (ioFailure) {
                assertThat(cause).as(step + " cause").isNotNull();
                assertThat(IOException.class.isAssignableFrom(cause)).as(step + " cause is an IOException").isTrue();
                assertThat(IOException.class.isAssignableFrom(reference.cause)).as(step + " ref cause").isTrue();
            } else {
                assertThat(cause).as(step + " cause").isEqualTo(reference.cause);
            }
        }
    }

    /** The named mutations of {@code rich} the oracle walks (plan D4); seeded truncations come separately. */
    static Map<String, byte[]> mutations(byte[] rich) throws IOException {
        ObjectNode tree = (ObjectNode) JSON.readTree(rich);
        String text = new String(rich, StandardCharsets.UTF_8);
        java.util.LinkedHashMap<String, byte[]> m = new java.util.LinkedHashMap<>();
        m.put("trailing-garbage", (text + "x").getBytes(StandardCharsets.UTF_8));
        m.put("trailing-object", (text + "{}").getBytes(StandardCharsets.UTF_8));
        m.put("unknown-property", bytes(tree.deepCopy().put("unknownProperty495", 1)));
        m.put("mistyped-count", bytes(tree.deepCopy().put("artifactCount", "many")));
        m.put("blank-generation", bytes(tree.deepCopy().put("generationId", " ")));
        ObjectNode absent = tree.deepCopy();
        absent.remove("generationId");
        m.put("absent-generation", bytes(absent));
        m.put("repeated-generation", text.replaceFirst("\\{", "{\"generationId\":\"generation-repeat\",")
                .getBytes(StandardCharsets.UTF_8));
        m.put("generation-not-string", bytes(tree.deepCopy().put("generationId", 7)));
        m.put("root-array", "[]".getBytes(StandardCharsets.UTF_8));
        m.put("root-null", "null".getBytes(StandardCharsets.UTF_8));
        m.put("empty-file", new byte[0]);
        byte[] bom = new byte[rich.length + 3];
        bom[0] = (byte) 0xEF;
        bom[1] = (byte) 0xBB;
        bom[2] = (byte) 0xBF;
        System.arraycopy(rich, 0, bom, 3, rich.length);
        m.put("utf8-bom", bom);
        m.put("utf16le", text.getBytes(StandardCharsets.UTF_16LE));
        m.put("utf16be", text.getBytes(StandardCharsets.UTF_16BE));
        // Written as text: over-limit tokens cannot pass through readTree (the limit applies there too).
        m.put("number-over-length", text.replaceFirst("\"details\"\\s*:\\s*\\{",
                "\"details\":{\"longNumber\":1" + "0".repeat(1_200) + ",").getBytes(StandardCharsets.UTF_8));
        m.put("nesting-near-limit", bytes(withDetail(tree, "deep", JSON.readTree(nested(900)))));
        m.put("nesting-over-limit", text.replaceFirst("\"details\"\\s*:\\s*\\{", "\"details\":{\"over\":" + nested(1_100) + ",")
                .getBytes(StandardCharsets.UTF_8));
        return m;
    }

    /** One string longer than Jackson's default 20,000,000-char limit, inside a details value. */
    static byte[] stringOverLimit(byte[] rich) throws IOException {
        String text = new String(rich, StandardCharsets.UTF_8);
        return text.replaceFirst("\"details\"\\s*:\\s*\\{", "\"details\":{\"huge\":\"" + "a".repeat(20_000_100) + "\",")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static ObjectNode withDetail(ObjectNode tree, String key, com.fasterxml.jackson.databind.JsonNode value) {
        ObjectNode copy = tree.deepCopy();
        ObjectNode details = (ObjectNode) copy.path("diagnostics").get(copy.path("diagnostics").size() - 1).path("details");
        details.set(key, value);
        return copy;
    }

    private static String nested(int depth) {
        return "[".repeat(depth) + "1" + "]".repeat(depth);
    }

    static byte[] bytes(ObjectNode node) throws IOException {
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(node);
    }

    static List<String> names(Map<String, byte[]> inputs) {
        return List.copyOf(inputs.keySet());
    }
}
