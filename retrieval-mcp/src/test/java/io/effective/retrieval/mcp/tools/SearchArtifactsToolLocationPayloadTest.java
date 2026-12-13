package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;


/**
 * Feature 127 (T013): {@link SearchArtifactsTool#toPayload} emits {@code kind}, {@code module},
 * {@code moduleSource}, and {@code location} in BOTH full and concise projections. Line keys are
 * ABSENT (not present-with-null) for FILE_ONLY/UNKNOWN. {@code location} is ALWAYS present. Exact
 * assertions; asserts key-absence with {@code doesNotContainKey}.
 */
class SearchArtifactsToolLocationPayloadTest {

    // ====== ARTIFACT_RANGE — full and concise both emit all location fields ======

    @Test
    void fullProjectionEmitsKindModuleModuleSourceAndLocationWithLines() {
        // arrange
        RankedResult result = rangeResult();
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        // assert
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).hasSize(1);
        Map<String, Object> entry = data.getFirst();

        // kind, module, moduleSource
        assertThat(entry.get("kind")).isEqualTo("java.method");
        assertThat(entry.get("module")).isEqualTo("api");
        assertThat(entry.get("moduleSource")).isEqualTo("DECLARED");

        // location always present
        assertThat(entry).containsKey("location");
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");
        assertThat(loc).isNotNull();
        assertThat(loc.get("path")).isEqualTo("src/main/ServiceImpl.java");
        assertThat(loc.get("startLine")).isEqualTo(128);
        assertThat(loc.get("endLine")).isEqualTo(157);
        assertThat(loc.get("rangePrecision")).isEqualTo("ARTIFACT_RANGE");
        assertThat(loc.get("coordinateSource")).isEqualTo("PRIMARY_EVIDENCE");

        // 130: the compact ArtifactRef shape — artifactId (==id) and the flat sourceLocation string
        // are dropped; qualifiedName is omitted for this java.method (== id-suffix, Rule 2a).
        assertThat(entry).containsKeys("id", "name", "rank", "score", "matchPhase",
                "evidenceAvailable", "confidence");
        assertThat(entry).doesNotContainKeys("artifactId", "sourceLocation", "qualifiedName");
    }

    @Test
    void conciseProjectionEmitsKindModuleModuleSourceAndLocationWithLines() {
        // arrange
        RankedResult result = rangeResult();
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);

        // assert
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).hasSize(1);
        Map<String, Object> entry = data.getFirst();

        // new fields present in concise too
        assertThat(entry.get("kind")).isEqualTo("java.method");
        assertThat(entry.get("module")).isEqualTo("api");
        assertThat(entry.get("moduleSource")).isEqualTo("DECLARED");

        assertThat(entry).containsKey("location");
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");
        assertThat(loc.get("startLine")).isEqualTo(128);
        assertThat(loc.get("endLine")).isEqualTo(157);

        // concise still omits verbose keys
        assertThat(entry).doesNotContainKeys("explanation", "matchedFields", "matchedTokens");
    }

    // ====== FILE_ONLY — line keys ABSENT (not present-with-null) ======

    @Test
    void fileOnlyArtifactOmitsLineKeysFromLocation() {
        // arrange: FILE_ONLY result
        SourceLocation fileOnly = new SourceLocation("config/app.properties", null, null,
                RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult result = resultWithLocation("config.property", "root", ModuleSource.DEFAULTED, fileOnly);
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        // assert
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> entry = data.getFirst();
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");

        // location always present
        assertThat(loc).isNotNull();
        assertThat(loc.get("path")).isEqualTo("config/app.properties");
        assertThat(loc.get("rangePrecision")).isEqualTo("FILE_ONLY");
        assertThat(loc.get("coordinateSource")).isEqualTo("PRIMARY_EVIDENCE");

        // line keys ABSENT — not present-with-null
        assertThat(loc).doesNotContainKey("startLine");
        assertThat(loc).doesNotContainKey("endLine");
    }

    // ====== UNKNOWN — line keys ABSENT, no path ======

    @Test
    void unknownPrecisionOmitsLineKeys() {
        // arrange: UNKNOWN result (no coordinates at all)
        SourceLocation unknown = new SourceLocation(null, null, null,
                RangePrecision.UNKNOWN, CoordinateSource.NONE);
        RankedResult result = resultWithLocation("java.class", "root", ModuleSource.DEFAULTED, unknown);
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        // assert
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> entry = data.getFirst();
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");

        assertThat(loc).isNotNull();
        assertThat(loc.get("rangePrecision")).isEqualTo("UNKNOWN");
        assertThat(loc.get("coordinateSource")).isEqualTo("NONE");
        assertThat(loc).doesNotContainKey("startLine");
        assertThat(loc).doesNotContainKey("endLine");
    }

    // ====== in-memory (non-Lucene) result with null new fields — still emits location ======

    @Test
    void inMemoryResultWithNullLocationEmitsUnknownLocation() {
        // arrange: in-memory result (no Lucene — new fields are null)
        RankedResult result = new RankedResult(
                "java.class:com.example.Foo", "java.class:com.example.Foo",
                "Foo", "com.example.Foo",
                MatchPhase.PROBE, 1, 0.9,
                List.of("name"), "src/Foo.java", true,
                "probe match", Confidence.HEURISTIC, List.of());
        // kind/module/moduleSource/location are all null (13-arg constructor defaulting)

        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        // assert: location is always present — for null new fields, emit UNKNOWN/NONE
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> entry = data.getFirst();

        // location always present (C1)
        assertThat(entry).containsKey("location");
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");
        assertThat(loc).isNotNull();
        assertThat(loc.get("rangePrecision")).isEqualTo("UNKNOWN");
        assertThat(loc.get("coordinateSource")).isEqualTo("NONE");
        assertThat(loc).doesNotContainKey("startLine");
        assertThat(loc).doesNotContainKey("endLine");

        // kind/module: absent or present based on field — for null, omitted
        // (behavior under test: no half-built location)
    }

    // ====== moduleSource: DEFAULTED module is OMITTED (130 Rule 2) ======

    @Test
    void defaultedModuleIsOmitted() {
        // arrange: result with DEFAULTED moduleSource
        SourceLocation fileOnly = new SourceLocation("config/a.properties", null, null,
                RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult result = resultWithLocation("config.property", "root", ModuleSource.DEFAULTED, fileOnly);
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);

        // assert: 130 omits both module and moduleSource when the module is the DEFAULTED root
        // sentinel, so a default never looks discovered.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> entry = data.getFirst();
        assertThat(entry).doesNotContainKeys("module", "moduleSource");
    }

    // ====== flat sourceLocation key is DROPPED in favor of the location object (130 Rule 2) ======

    @Test
    void flatSourceLocationKeyIsDroppedInFavorOfLocationObject() {
        // arrange
        RankedResult result = rangeResult();
        AgentNavigationResponse<RankedResult> response = response(List.of(result));

        // act
        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL);

        // assert: 130 drops the redundant flat sourceLocation string (== location.path); only the
        // structured location object remains.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> entry = data.getFirst();
        assertThat(entry).doesNotContainKey("sourceLocation");
        assertThat(entry).containsKey("location");
    }

    // ====== helpers ======

    private static RankedResult rangeResult() {
        SourceLocation loc = new SourceLocation("src/main/ServiceImpl.java", 128, 157,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(
                "java.method:com.example.ServiceImpl#save()",
                "java.method:com.example.ServiceImpl#save()",
                "save", "com.example.ServiceImpl#save()",
                MatchPhase.EXACT, 1, 1.0,
                List.of("name"), "src/main/ServiceImpl.java:L128-L157",
                true, "Exact match", Confidence.EXACT, List.of(),
                "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static RankedResult resultWithLocation(String kind, String module,
            ModuleSource moduleSource, SourceLocation location) {
        return new RankedResult(
                kind + ":com.example.Thing",
                kind + ":com.example.Thing",
                "Thing", "com.example.Thing",
                MatchPhase.PROBE, 1, 0.9,
                List.of("name"), "src/Thing.java",
                false, "probe", Confidence.HEURISTIC, List.of(),
                kind, module, moduleSource, location);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> data) {
        return new AgentNavigationResponse<>(
                "gen-1", data, "test results",
                List.of(), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(data));
    }
}
