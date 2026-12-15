package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.coverage.TestReferencePayload;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.mcp.RecommendationDeliverySafetyTest.JSON;
import static io.effective.retrieval.mcp.RecommendationResponseSchemaTest.matches;
import static org.assertj.core.api.Assertions.assertThat;

class ReferencePrefixTest {
    private static final String SUBJECT = "java.class:p.Subject";
    private static final String CALLED = "test.junit.method:b.Invokes#run";
    private static final int LIMIT = 262144;

    private TestCoverageView coverage(String padding) {
        var caller = new TestCoverageView.CoverageEntry(CALLED,"test.junit.method","run"+padding,
                "call-evidence","INFERRED",false);
        var naming = new TestCoverageView.CoverageEntry("test.junit.method:p.SubjectTest#looks",
                "test.junit.method","looks","naming-only","HEURISTIC",false);
        return new TestCoverageView("ok",SUBJECT,"java.class","covered_by",List.of(caller,naming),
                new TestCoverageView.Notes(1,1,0,0),true,3,"legacy-followup");
    }

    private static int bytes(Map<String,Object> payload) {
        return ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
    }

    private static Map<String,Object> append(Map<String,Object> legacy, TestReferences refs) {
        var result = new LinkedHashMap<>(legacy);
        result.put("testReferences",TestReferencePayload.of(refs));
        return result;
    }

    private static void assertLegacy(Map<String,Object> result, Map<String,Object> baseline) {
        var actual = new LinkedHashMap<>(result);
        actual.remove("testReferences");
        assertThat(actual).isEqualTo(baseline);
        assertThat(actual.get("followupHandle")).isEqualTo("legacy-followup");
        assertThat(actual.get("truncated")).isEqualTo(true);
        assertThat(actual.get("omittedCount")).isEqualTo(3);
    }

    @Test
    void wholePrefixMatchesExhaustiveIndependentMeasurementAcrossHoistThreshold() {
        var view = coverage("😀".repeat(10));
        var legacy = GetTestCoverageTool.toPayload(view);
        var original = ResponseJson.toJson(legacy);
        var refs = ReferenceCachedReadTest.references(13);
        var measured = new TreeMap<Integer,Integer>();
        for (int n = 0; n <= refs.items().size(); n++) {
            var section = new TestReferences(refs.items().subList(0,n),n < 13);
            measured.put(n,bytes(append(legacy,section)));
        }
        // Removing a record can increase the compact size when it disables common defaults.
        assertThat(measured.get(8)).isLessThan(measured.get(7));
        for (int limit : measured.values()) {
            for (int delta : List.of(-1,0,1)) {
                int ceiling = limit+delta;
                int expected = measured.entrySet().stream().filter(e -> e.getValue() <= ceiling)
                        .mapToInt(Map.Entry::getKey).max().orElse(-1);
                var result = TestReferencePayload.fit(refs,legacy,ceiling);
                if (expected < 0) {
                    assertThat(result).isNull();
                } else {
                    assertThat(result.items()).containsExactlyElementsOf(refs.items().subList(0,expected));
                    assertThat(result.partial()).isEqualTo(expected<13);
                    assertThat(bytes(append(legacy,result))).isEqualTo(measured.get(expected));
                }
                assertThat(ResponseJson.toJson(legacy)).isEqualTo(original);
                assertThat(refs.items()).hasSize(13);
                assertThat(refs.partial()).isFalse();
            }
        }
    }

    @Test
    void viewWithReferencesCannotChangeTheLegacySizeEstimator() throws Exception {
        var view = coverage("界".repeat(100));
        var json = JSON.writeValueAsBytes(view);
        assertThat(JSON.readTree(json).has("testReferences")).isFalse();
        for (int n : List.of(1,7,8,50)) {
            var extended = view.withTestReferences(ReferenceCachedReadTest.references(n));
            assertThat(JSON.writeValueAsBytes(extended)).containsExactly(json);
            var actual = GetTestCoverageTool.toPayload(extended);
            assertThat(actual).containsKey("testReferences");
            assertLegacy(actual,GetTestCoverageTool.toPayload(view));
            assertThat(bytes(actual)).isGreaterThan(bytes(GetTestCoverageTool.toPayload(view)));
        }
    }

    @Test
    void aSingleRecordUsesTheSameKeysAsTheSchemaWithoutSyntheticEvidence() throws Exception {
        var payload = TestReferencePayload.of(ReferenceCachedReadTest.references(1));
        var section = JSON.readTree(ResponseJson.toJson(payload));
        assertThat(section.has("itemsDefaults")).isFalse();
        var row = section.at("/items/0");
        var keys = new ArrayList<String>();
        row.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).containsExactlyInAnyOrder("subjectId","testClassId","testClass","sourceId",
                "linkId","ownerId","sourcePath","lineStart","lineEnd","precision","producer","reason","confidence");
        assertThat(row.get("confidence").asText()).isEqualTo("INFERRED");
        assertThat(row.get("precision").asText()).isEqualTo("EXACT_RANGE");
        assertThat(row.get("lineStart").asInt()).isEqualTo(7);
        assertThat(row.get("lineEnd").asInt()).isEqualTo(7);
        assertThat(row.get("subjectId").asText()).isEqualTo(SUBJECT);
        assertThat(row.get("linkId").asText()).isEqualTo("reference-0");
        assertThat(row.get("sourceId").asText()).isEqualTo("java.class:b.C0");
        assertThat(row.get("testClass").asText()).isEqualTo("b.C0");
        assertThat(row.get("ownerId").asText()).isEqualTo("test.junit.method:b.C0#test");
        assertThat(row.get("sourcePath").asText()).isEqualTo("checks/界/C0.java");
        assertThat(row.get("producer").asText()).isEqualTo("java-source");
        assertThat(row.get("reason").asText()).isEqualTo("use:field");
    }

    @Test
    void preexistingPartialCannotBecomeCompleteAfterPacking() {
        var legacy = GetTestCoverageTool.toPayload(coverage(""));
        var refs = new TestReferences(ReferenceCachedReadTest.references(4).items(),true);
        assertThat(TestReferencePayload.fit(refs,legacy,LIMIT)).isEqualTo(refs);
        var empty = new TestReferences(List.of(),true);
        assertThat(TestReferencePayload.fit(empty,legacy,LIMIT)).isEqualTo(empty);
        int onlyEmpty = bytes(append(legacy,empty));
        assertThat(TestReferencePayload.fit(refs,legacy,onlyEmpty)).isEqualTo(empty);
        assertThat(TestReferencePayload.fit(refs,legacy,onlyEmpty-1)).isNull();
        assertThat(TestReferencePayload.fit(refs,legacy,bytes(legacy))).isNull();
    }

    @Test
    void originalCoverageExactlyAtHardLimitCannotBeDisplaced() {
        int overhead = bytes(GetTestCoverageTool.toPayload(coverage("")));
        var view = coverage("p".repeat(LIMIT-overhead));
        var legacy = GetTestCoverageTool.toPayload(view);
        assertThat(bytes(legacy)).isEqualTo(LIMIT);
        var refs = ReferenceCachedReadTest.references(8);
        var after = GetTestCoverageTool.toPayload(view.withTestReferences(refs));
        assertThat(after).isEqualTo(legacy);
        assertThat(ResponseJson.toJson(after)).isEqualTo(ResponseJson.toJson(legacy));
        assertThat(after).doesNotContainKey("testReferences");
    }

    @Test
    void exactHardLimitIncludesWholeSingleWitnessAndOneByteLessKeepsOnlyCaveat() throws Exception {
        var refs = ReferenceCachedReadTest.references(1);
        var original = GetTestCoverageTool.toPayload(coverage(""));
        int overhead = bytes(append(original,refs));
        String padding = "p".repeat(LIMIT-overhead);
        var exact = GetTestCoverageTool.toPayload(coverage(padding).withTestReferences(refs));
        assertLegacy(exact,GetTestCoverageTool.toPayload(coverage(padding)));
        assertThat(bytes(exact)).isEqualTo(LIMIT);
        var row = JSON.readTree(ResponseJson.toJson(exact)).at("/testReferences/items/0");
        assertThat(row.path("sourcePath").asText()).isEqualTo("checks/界/C0.java");
        assertThat(row.path("testClassId").asText()).isEqualTo("java.class:b.C0");
        assertThat(row.path("ownerId").asText()).isEqualTo("test.junit.method:b.C0#test");
        assertThat(row.path("reason").asText()).isEqualTo("use:field");
        var tight = GetTestCoverageTool.toPayload(coverage(padding+"x").withTestReferences(refs));
        assertLegacy(tight,GetTestCoverageTool.toPayload(coverage(padding+"x")));
        assertThat(bytes(tight)).isLessThanOrEqualTo(LIMIT);
        var section = JSON.readTree(ResponseJson.toJson(tight)).path("testReferences");
        assertThat(section.has("items")).isFalse();
        assertThat(section.path("caveat").asText()).isEqualTo(refs.caveat());
        assertThat(section.path("partial").asBoolean()).isTrue();
    }

    @Test
    void oversizedFirstWitnessCannotBeSkippedToServeAConvenientLaterOne() throws Exception {
        var first = new TestReferences.Item(SUBJECT,"java.class:a.A","a.A","java.class:a.A","large",
                "test.junit.method:a.A#x","界".repeat(100000),1,1,EvidencePrecision.EXACT_RANGE,
                "java-source","use:field",Confidence.EXACT);
        var small = ReferenceCachedReadTest.references(1).items().getFirst();
        var refs = new TestReferences(List.of(first,small),false);
        var view = coverage("");
        var actual = GetTestCoverageTool.toPayload(view.withTestReferences(refs));
        assertLegacy(actual,GetTestCoverageTool.toPayload(view));
        var json = JSON.readTree(ResponseJson.toJson(actual));
        assertThat(json.at("/testReferences/partial").asBoolean()).isTrue();
        assertThat(json.at("/testReferences/items").isMissingNode()).isTrue();
        assertThat(json.at("/entries/0/targetId").asText()).isEqualTo(CALLED);
    }

    @Test
    void defaultsRoundTripWithAnOverrideAndCannotConcealMissingEvidence() throws Exception {
        var rows = new ArrayList<>(ReferenceCachedReadTest.references(20).items());
        rows.set(19,new TestReferences.Item(SUBJECT,"java.class:b.Last","b.Last","java.class:b.Last",
                "last-link","test.junit.method:b.Last#x","custom/Last.java",9,12,
                EvidencePrecision.EXACT_RANGE,"java-source","use:new",Confidence.EXACT));
        var view = coverage("").withTestReferences(new TestReferences(rows,false));
        var response = JSON.readTree(ResponseJson.toJson(GetTestCoverageTool.toPayload(view)));
        JsonNode section = response.path("testReferences");
        assertThat(section.path("items").size()).isEqualTo(20);
        var defaults = (ObjectNode)section.get("itemsDefaults");
        assertThat(defaults.path("subjectId").asText()).isEqualTo(SUBJECT);
        assertThat(defaults.path("confidence").asText()).isEqualTo("INFERRED");
        for (int i=0; i<20; i++) {
            var restored = defaults.deepCopy();
            restored.setAll((ObjectNode)section.get("items").get(i));
            var original = rows.get(i);
            assertThat(restored.path("reason").asText()).isEqualTo(original.reason());
            assertThat(restored.path("producer").asText()).isEqualTo(original.producer());
            assertThat(restored.path("confidence").asText()).isEqualTo(original.confidence().name());
            assertThat(restored.path("testClass").asText()).isEqualTo(original.testClass());
            assertThat(restored.path("sourcePath").asText()).isEqualTo(original.sourcePath());
            assertThat(restored.path("ownerId").asText()).isEqualTo(original.ownerId());
            assertThat(restored.path("lineStart").asInt()).isEqualTo(original.lineStart());
            assertThat(restored.path("lineEnd").asInt()).isEqualTo(original.lineEnd());
        }
        assertThat(matches("get_test_coverage",response)).isTrue();
        defaults.remove("subjectId");
        assertThat(matches("get_test_coverage",response)).isFalse();
    }
}
