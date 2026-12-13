package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US1 (T018): the compact {@code search_artifacts} payload contract.
 *
 * <p>Asserts on the production-compacted tree ({@link ResponseJson#compact}) — the bytes an agent
 * actually receives — that each record carries the compact {@code ArtifactRef} field set, that
 * {@code artifactId}/the flat {@code sourceLocation} string are absent, that a large homogeneous
 * page hoists its constant fields into {@code dataDefaults} (and a small one does not), and that
 * Rule 2a omits {@code qualifiedName} only when it equals the id suffix (retained for spring.bean).
 */
class SearchArtifactsCompactPayloadTest {

    private static final String JAVA_METHOD_ID =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";
    private static final String JAVA_METHOD_QN =
            "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)"; // == id suffix → omitted
    private static final String SPRING_BEAN_ID = "spring.bean:patientService";
    private static final String SPRING_BEAN_QN = "org.openmrs.api.PatientService"; // != id suffix → retained

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compact(AgentNavigationResponse<RankedResult> response, DetailLevel p) {
        return (Map<String, Object>) ResponseJson.compact(SearchArtifactsTool.toPayload(response, p));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> data(Map<String, Object> payload) {
        return (List<Map<String, Object>>) payload.get("data");
    }

    @Test
    void recordOmitsArtifactIdAndFlatSourceLocationAndCarriesCompactFieldSet() {
        AgentNavigationResponse<RankedResult> response = response(List.of(javaMethod(1)));

        Map<String, Object> entry = data(compact(response, DetailLevel.STANDARD)).getFirst();

        // Compact ArtifactRef identity + appended ranking fields (CONCISE omits presentation keys).
        assertThat(entry).containsOnlyKeys("id", "name", "kind", "module", "moduleSource",
                "location", "confidence", "matchPhase", "rank", "score", "evidenceAvailable");
        // Droppable redundant fields are absent.
        assertThat(entry).doesNotContainKeys("artifactId", "sourceLocation");
        assertThat(entry.get("id")).isEqualTo(JAVA_METHOD_ID);
        // location is the structured object; the flat string is gone.
        assertThat(entry.get("location")).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) entry.get("location");
        assertThat(loc).containsEntry("path", "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java");
        assertThat(loc).containsEntry("startLine", 128).containsEntry("endLine", 145);
        assertThat(loc).containsEntry("rangePrecision", "ARTIFACT_RANGE");
    }

    @Test
    void rule2aOmitsQualifiedNameForJavaMethodButRetainsItForSpringBean() {
        Map<String, Object> javaEntry =
                data(compact(response(List.of(javaMethod(1))), DetailLevel.STANDARD)).getFirst();
        assertThat(javaEntry).doesNotContainKey("qualifiedName"); // == id suffix → omitted (Rule 2a)

        Map<String, Object> beanEntry =
                data(compact(response(List.of(springBean(1))), DetailLevel.STANDARD)).getFirst();
        assertThat(beanEntry).containsEntry("qualifiedName", SPRING_BEAN_QN); // != id suffix → retained
    }

    @Test
    void fullProjectionAddsPresentationKeysOnlyWhenNonEmpty() {
        // matchedTokens supplied non-empty so FULL genuinely carries all three presentation fields.
        Map<String, Object> entry =
                data(compact(response(List.of(javaMethod(1))), DetailLevel.FULL)).getFirst();
        assertThat(entry).containsKeys("matchedFields", "explanation", "matchedTokens");
        assertThat(entry.get("matchedTokens")).isEqualTo(List.of("savePatient", "patient"));
    }

    @Test
    void largeHomogeneousPageHoistsConstantFieldsIntoDataDefaults() {
        // 10 results sharing kind/module/moduleSource/matchPhase/confidence/evidenceAvailable (≥ N=8)
        // but with per-record id/name/score/location, so only the truly constant fields hoist.
        List<RankedResult> results = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            results.add(distinctJavaMethod(i));
        }
        Map<String, Object> payload = compact(response(results), DetailLevel.STANDARD);

        assertThat(payload).containsKey("dataDefaults");
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) payload.get("dataDefaults");
        // The constant top-level entry fields are hoisted once.
        assertThat(defaults).containsEntry("kind", "java.method")
                .containsEntry("module", "api")
                .containsEntry("moduleSource", "DECLARED")
                .containsEntry("matchPhase", "EXACT")
                .containsEntry("confidence", "EXACT")
                .containsEntry("evidenceAvailable", true);
        // The per-record varying fields stay on each element; the hoisted keys are stripped from them.
        List<Map<String, Object>> data = data(payload);
        assertThat(data).hasSize(10);
        assertThat(data.getFirst()).containsKeys("id", "name", "rank", "score", "location")
                .doesNotContainKeys("kind", "module", "moduleSource", "matchPhase", "confidence",
                        "evidenceAvailable");
        // Reconstruction: {...defaults, ...record} restores the hoisted constants on every element.
        for (Map<String, Object> record : data) {
            Map<String, Object> merged = new java.util.LinkedHashMap<>(defaults);
            merged.putAll(record);
            assertThat(merged).containsEntry("kind", "java.method").containsEntry("matchPhase", "EXACT");
        }
    }

    @Test
    void smallPageDoesNotEmitDataDefaults() {
        List<RankedResult> results = new ArrayList<>();
        for (int i = 1; i <= 7; i++) { // < N=8
            results.add(distinctJavaMethod(i));
        }
        Map<String, Object> payload = compact(response(results), DetailLevel.STANDARD);

        assertThat(payload).doesNotContainKey("dataDefaults");
        // Small page stays self-describing: each record keeps its own constant fields.
        assertThat(data(payload).getFirst()).containsEntry("kind", "java.method")
                .containsEntry("matchPhase", "EXACT");
    }

    // ====== fixtures ======

    private static RankedResult javaMethod(int rank) {
        SourceLocation loc = new SourceLocation(
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java", 128, 145,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(
                JAVA_METHOD_ID, JAVA_METHOD_ID, "savePatient", JAVA_METHOD_QN,
                MatchPhase.EXACT, rank, 0.98, List.of("name"),
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java",
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("savePatient", "patient"),
                "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static RankedResult springBean(int rank) {
        SourceLocation loc = new SourceLocation(
                "api/src/main/java/org/openmrs/api/PatientService.java", 10, 10,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(
                SPRING_BEAN_ID, SPRING_BEAN_ID, "patientService", SPRING_BEAN_QN,
                MatchPhase.EXACT, rank, 0.92, List.of("name"),
                "api/src/main/java/org/openmrs/api/PatientService.java",
                true, "Bean id match", Confidence.EXACT,
                List.of("patientService"),
                "spring.bean", "api", ModuleSource.DECLARED, loc);
    }

    /** A java.method with per-rank-distinct id/name/score/location (constant kind/module/etc). */
    private static RankedResult distinctJavaMethod(int rank) {
        String id = "java.method:org.openmrs.api.impl.PatientServiceImpl#save" + rank + "(Patient)";
        String qn = "org.openmrs.api.impl.PatientServiceImpl#save" + rank + "(Patient)"; // == id suffix
        String path = "api/src/main/java/org/openmrs/api/impl/Svc" + rank + ".java";
        SourceLocation loc = new SourceLocation(path, 100 + rank, 110 + rank,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(id, id, "save" + rank, qn,
                MatchPhase.EXACT, rank, 0.99 - rank * 0.01, List.of("name"), path,
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("save"), "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        return new AgentNavigationResponse<>(
                "generation-search-compact", results, results.size() + " result(s)",
                ids, false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(results));
    }
}
