package io.effective.retrieval.tests.context;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.runtime.context.Packet498Projection;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 T025: the Java half of {@code evidence/packet_census.py analyze}. A tool, not a test: it runs only under
 * {@code -Dcensus498.dir=<dir>} (the directory holding the four served {@code *.jsonl} files) and writes
 * {@code <dir>/java-checks.json}:
 * <ul>
 *   <li>{@code sc002}: per request id, whether the head equal-arm text equals {@link Packet498Projection} of the base
 *       text, byte for byte — the projection the pre-498 captures already proved (PacketPromptNoOpTest), not a
 *       Python re-implementation of {@code ResponseJson.compact};</li>
 *   <li>{@code sc004}: every head packet of both arms validated against the head tree's SERVED outputSchema with the
 *       same {@link SchemaValidator} the stored-golden test uses; failures keyed {@code rid@arm}.</li>
 * </ul>
 */
class Census498Check {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void writeTheJavaChecks() throws IOException {
        String dir = System.getProperty("census498.dir");
        assumeTrue(dir != null && !dir.isBlank(), "a census tool: runs only under -Dcensus498.dir");
        Path d = Path.of(dir);
        Map<String, JsonNode> baseEqual = load(d.resolve("base-equal.jsonl"));
        Map<String, JsonNode> headEqual = load(d.resolve("head-equal.jsonl"));
        Map<String, Boolean> sc002 = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : baseEqual.entrySet()) {
            JsonNode h = headEqual.get(e.getKey());
            if (ok(e.getValue()) && h != null && ok(h)) {
                sc002.put(e.getKey(), Packet498Projection.apply(e.getValue().get("text").asText())
                        .equals(h.get("text").asText()));
            }
        }
        JsonNode schema = ServedSchemas.served().outputSchema("assemble_related_context");
        Map<String, List<String>> sc004 = new LinkedHashMap<>();
        int validated = 0;
        for (String arm : List.of("equal", "default")) {
            for (Map.Entry<String, JsonNode> e : load(d.resolve("head-" + arm + ".jsonl")).entrySet()) {
                if (!ok(e.getValue())) {
                    continue;
                }
                validated++;
                List<SchemaValidator.Violation> v = SchemaValidator.validate(schema,
                        OutputClosureReplyTest.restore(JSON.readTree(e.getValue().get("text").asText())));
                if (!v.isEmpty()) {
                    sc004.put(e.getKey() + "@" + arm, v.stream().map(Object::toString).toList());
                }
            }
        }
        ObjectNode out = JSON.createObjectNode();
        out.set("sc002", JSON.valueToTree(sc002));
        out.put("sc004Packets", validated);
        out.set("sc004", JSON.valueToTree(sc004));
        Files.writeString(d.resolve("java-checks.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out),
                StandardCharsets.UTF_8);
    }

    private static boolean ok(JsonNode rec) {
        return rec.path("ok").asBoolean(false) && rec.path("text").isTextual();
    }

    private static Map<String, JsonNode> load(Path jsonl) throws IOException {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(jsonl, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                JsonNode n = JSON.readTree(line);
                out.put(n.get("rid").asText(), n);
            }
        }
        return out;
    }
}
