package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 523 T002/T010 — serves every plan D6 request on the BOUNDARY fixture and records the raw and restored
 * replies, plus the output-schema branches each restored reply matches ({@code -Dserved523.probe=<dir>}; the file is
 * {@code -Dserved523.probeFile}, default {@code served-replies.json}). Run before the schema it produced T002's
 * {@code served-replies-base.json}; at head it publishes SC-002's per-reply branch counts.
 */
@EnabledIfSystemProperty(named = "served523.probe", matches = ".+")
class TraceBoundaryFlowProbeTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void probe() throws Exception {
        Path out = Path.of(System.getProperty("served523.probe"));
        Files.createDirectories(out);
        Map<String, Map<String, Object>> requests = new LinkedHashMap<>();
        requests.put("forward-resolved", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET"));
        requests.put("forward-resolvedNoMethod", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE));
        requests.put("forward-archive", Map.of("entrypoint", ServedReplyBoundaryFixture.ARCHIVE_ROUTE));
        requests.put("forward-unresolved", Map.of("entrypoint", ServedReplyBoundaryFixture.ORPHAN_ROUTE));
        requests.put("forward-filterRemovedAll", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE,
                "method", "DELETE"));
        requests.put("forward-noMatch", Map.of("entrypoint", "/nope"));
        requests.put("reverse-resolved", Map.of("tableName", ServedReplyBoundaryFixture.TABLE));
        requests.put("reverse-noRows", Map.of("tableName", ServedReplyBoundaryFixture.EMPTY_TABLE));
        requests.put("reverse-noMatch", Map.of("tableName", "nope"));
        requests.put("forward-deferral", Map.of("entrypoint", ServedReplyBoundaryFixture.ROUTE, "method", "GET",
                "deliveryPolicy", "defer"));
        requests.put("reverse-deferral", Map.of("tableName", ServedReplyBoundaryFixture.TABLE,
                "deliveryPolicy", "defer"));
        ObjectNode all = JSON.createObjectNode();
        try (ServedReplyBoundaryFixture fixture = new ServedReplyBoundaryFixture(
                Files.createTempDirectory("served-reply-523-boundary"))) {
            for (var e : requests.entrySet()) {
                record(all, e.getKey(), e.getValue(), ServedReplyFixture.call(fixture.gateway, "trace_boundary_flow",
                        e.getValue()));
            }
            ServedReplyFixture.Reply first = ServedReplyFixture.call(fixture.gateway, "trace_boundary_flow",
                    requests.get("forward-resolved"));
            String cursor = first.restored().path("continuation").path("cursor").asText(null);
            int page = 2;
            while (cursor != null && page < 10) {
                Map<String, Object> next = new LinkedHashMap<>(requests.get("forward-resolved"));
                next.put("cursor", cursor);
                ServedReplyFixture.Reply reply = ServedReplyFixture.call(fixture.gateway, "trace_boundary_flow", next);
                record(all, "forward-page" + page, next, reply);
                cursor = reply.restored().path("continuation").path("cursor").asText(null);
                page++;
            }
            Map<String, Object> audit = Map.of("entrypoint", ServedReplyBoundaryFixture.AUDIT_ROUTE);
            ServedReplyFixture.Reply auditFirst = ServedReplyFixture.call(fixture.gateway, "trace_boundary_flow",
                    audit);
            record(all, "forward-auditPage1", audit, auditFirst);
            String auditCursor = auditFirst.restored().path("continuation").path("cursor").asText(null);
            if (auditCursor != null) {
                Map<String, Object> next = new LinkedHashMap<>(audit);
                next.put("cursor", auditCursor);
                record(all, "forward-testsOnly", next, ServedReplyFixture.call(fixture.gateway,
                        "trace_boundary_flow", next));
            }
        }
        // The gateway's bounded wrapper: F1's no-match payload through a descriptor capped at 250 bytes.
        Map<String, Object> boundedRequest = Map.of("entrypoint", ServedReplyStates.X);
        record(all, "bounded", boundedRequest, ServedReplyFixture.call(
                ServedReplyConformanceTest.capped("trace_boundary_flow", 250), "trace_boundary_flow", boundedRequest));
        Files.writeString(out.resolve(System.getProperty("served523.probeFile", "served-replies.json")),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(all), StandardCharsets.UTF_8);
    }

    private static void record(ObjectNode all, String name, Map<String, Object> request,
            ServedReplyFixture.Reply reply) {
        ObjectNode node = all.putObject(name);
        node.set("request", JSON.valueToTree(request));
        node.set("raw", reply.wire());
        node.set("restored", reply.restored());
        JsonNode schema = ServedSchemas.served().outputSchema("trace_boundary_flow");
        List<JsonNode> branches = ServedReplyConformanceTest.branches(schema);
        ArrayNode matches = node.putArray("matchingBranches");
        for (int i = 0; i < branches.size(); i++) {
            if (SchemaValidator.validate(ServedReplyConformanceTest.withDefs(schema, branches.get(i)),
                    reply.restored()).isEmpty()) {
                matches.add(i);
            }
        }
    }
}
