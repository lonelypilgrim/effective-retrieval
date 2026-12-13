package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (FR-006 guard; research R5). {@code HoistPolicy.DEFAULT} exempts every array keyed
 * {@code artifacts} from the generic hoist, so the grouped search page's per-file member lists never
 * grow a third merge layer. That exemption is keyed on the NAME, so it is only safe while no other
 * payload emits an {@code artifacts} array of maps: one that did would silently stop being hoisted.
 * This walks the WIRE (Rule 1 and Rule 3 applied) of every 398 conformance page case, a set of other
 * served tools, and the impact / traverse / fix-context served goldens.
 */
class NoOtherArtifactsArrayTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final List<String> SERVED_GOLDENS = List.of(
            "/uncertainty/served-impact-uncertainty-golden.json",
            "/whynot254/traverse-nonempty-golden.json",
            "/fixcontext/served-fix-context-subcap-golden.json",
            "/fixcontext/served-change-packet-evolved-golden.json");

    /** JSON paths at which an {@code artifacts} array holding at least one object occurs. */
    static List<String> artifactsArraysOfMaps(JsonNode node, String path) {
        List<String> hits = new ArrayList<>();
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                JsonNode value = field.getValue();
                String here = path + "." + field.getKey();
                if ("artifacts".equals(field.getKey()) && value.isArray()) {
                    for (JsonNode element : value) {
                        if (element.isObject()) {
                            hits.add(here);
                            break;
                        }
                    }
                }
                hits.addAll(artifactsArraysOfMaps(value, here));
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                hits.addAll(artifactsArraysOfMaps(node.get(i), path + "[" + i + "]"));
            }
        }
        return hits;
    }

    private static List<String> onTheWire(Object page, String label) throws Exception {
        return artifactsArraysOfMaps(JSON.readTree(ResponseJson.toJson(page)), label);
    }

    @Test
    void theWalkerFindsANestedArtifactsArrayOfMapsAndIgnoresScalarOnes() throws Exception {
        // The positive control: without it an always-empty walker passes every assertion below.
        Map<String, Object> planted = new LinkedHashMap<>();
        planted.put("files", List.of(Map.of("path", "A.java",
                "artifacts", List.of(Map.of("id", "java.class:A")))));
        planted.put("summary", Map.of("artifacts", List.of("java.class:A", "java.class:B")));
        assertThat(onTheWire(planted, "$")).containsExactly("$.files[0].artifacts");
    }

    @Test
    void noConformancePageCarriesAnArtifactsArrayOfMaps() throws Exception {
        Map<String, List<String>> offenders = new LinkedHashMap<>();
        for (OutputRequiredConformanceTest.PageCase c : OutputRequiredConformanceTest.pageCases()) {
            Object page = OutputRequiredConformanceTest.fixture().invoke(c.tool(), c.request());
            List<String> hits = onTheWire(page, "$");
            if ("file".equals(c.request().get("groupBy"))) {
                // The one page the exemption exists for: it MUST carry the per-file member lists, and
                // nowhere else — a stray `artifacts` array of maps elsewhere on it is still an offender.
                assertThat(hits).as("the grouped page serves its members under files[].artifacts")
                        .isNotEmpty()
                        .allMatch(h -> h.matches("\\$\\.files\\[\\d+]\\.artifacts"));
                continue;
            }
            if (!hits.isEmpty()) {
                offenders.put(c.tool() + "/" + c.label(), hits);
            }
        }
        String id = OutputRequiredConformanceTest.artifactId();
        Map<String, Map<String, Object>> others = new LinkedHashMap<>();
        others.put("impact", Map.of("artifactId", id));
        others.put("describe_artifact_structure", Map.of("artifactId", id));
        others.put("assemble_fix_context", Map.of("query", "Greeter greet"));
        others.put("assemble_related_context", Map.of("prompt", "how does Greeter greet"));
        others.put("resolve_symbol", Map.of("name", "Greeter"));
        others.put("get_architecture", Map.of());
        for (Map.Entry<String, Map<String, Object>> e : others.entrySet()) {
            Object page = OutputRequiredConformanceTest.fixture().invoke(e.getKey(), e.getValue());
            assertThat(JSON.readTree(ResponseJson.toJson(page)).has("error"))
                    .as("%s must serve a real page, not an error envelope (a vacuous case): %s",
                            e.getKey(), page)
                    .isFalse();
            List<String> hits = onTheWire(page, "$");
            if (!hits.isEmpty()) {
                offenders.put(e.getKey(), hits);
            }
        }
        assertThat(offenders)
                .as("only a groupBy=file search page may carry an `artifacts` array of maps — the "
                        + "hoister exempts that key by name (FR-006)")
                .isEmpty();
    }

    @Test
    void noServedGoldenCarriesAnArtifactsArrayOfMaps() throws Exception {
        Map<String, List<String>> offenders = new LinkedHashMap<>();
        for (String resource : SERVED_GOLDENS) {
            try (InputStream in = NoOtherArtifactsArrayTest.class.getResourceAsStream(resource)) {
                assertThat(in).as("served golden %s must exist", resource).isNotNull();
                List<String> hits = artifactsArraysOfMaps(JSON.readTree(in), "$");
                if (!hits.isEmpty()) {
                    offenders.put(resource, hits);
                }
            }
        }
        assertThat(offenders).isEmpty();
    }
}
