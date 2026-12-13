package io.effective.retrieval.tests.output;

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
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US1 (T020) — losslessness proof (SC-002, information-preserving) for the compact
 * search payload. A consumer reconstructs the pre-feature per-record information from the compact
 * form by: (1) merging each {@code <key>Defaults} back into every element, (2) restoring
 * {@code artifactId = id} — and, since feature 407, {@code row.location = {...KDefaults.location,
 * ...row.location}} — (3) restoring {@code sourceLocation = location.path}, and (4) under Rule
 * 2a restoring an absent {@code qualifiedName = id.substring(id.indexOf(':')+1)}. The reconstructed
 * record must carry every field of the original {@link RankedResult} identity.
 */
class SearchReconstructionRoundTripTest {

    @Test
    void reconstructsOriginalIdentityForLargeHomogeneousPageWithDataDefaults() {
        List<RankedResult> originals = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            originals.add(javaMethod(i)); // qualifiedName == id suffix → omitted under Rule 2a
        }
        assertRoundTrips(originals);
    }

    @Test
    void reconstructsLocationThroughTheTwoLevelMergeWithADissentingRow() {
        // Feature 407 (T028, FR-009): nine rows share rangePrecision/coordinateSource and one dissents
        // on rangePrecision. Both keys hoist into dataDefaults.location (one dissenter <= 10%), the
        // dissenter keeps its own value, and only the TWO-level merge gives every row its location back.
        List<RankedResult> originals = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            originals.add(javaMethod(i));
        }
        originals.add(springBean(10));
        @SuppressWarnings("unchecked")
        Map<String, Object> compacted = (Map<String, Object>) ResponseJson.compact(
                SearchArtifactsTool.toPayload(response(originals), DetailLevel.FULL));
        @SuppressWarnings("unchecked")
        Map<String, Object> defaultsLocation = (Map<String, Object>) ((Map<String, Object>) compacted
                .get("dataDefaults")).get("location");
        assertThat(defaultsLocation).as("precondition: a non-empty dataDefaults.location")
                .containsEntry("rangePrecision", "ARTIFACT_RANGE")
                .containsEntry("coordinateSource", "PRIMARY_EVIDENCE");
        assertRoundTrips(originals);
    }

    @Test
    void reconstructsOriginalIdentityForMixedKindSmallPage() {
        // No dataDefaults (small page); spring.bean retains qualifiedName, java.method omits it.
        assertRoundTrips(List.of(javaMethod(1), springBean(2)));
    }

    /** Compact → reconstruct → assert every original identity field is recovered for each record. */
    @SuppressWarnings("unchecked")
    private void assertRoundTrips(List<RankedResult> originals) {
        AgentNavigationResponse<RankedResult> response = response(originals);
        Map<String, Object> compacted =
                (Map<String, Object>) ResponseJson.compact(SearchArtifactsTool.toPayload(response, DetailLevel.FULL));

        Map<String, Object> dataDefaults = (Map<String, Object>) compacted.getOrDefault(
                "dataDefaults", Map.of());
        List<Map<String, Object>> records = (List<Map<String, Object>>) compacted.get("data");
        assertThat(records).hasSameSizeAs(originals);

        for (int i = 0; i < originals.size(); i++) {
            RankedResult original = originals.get(i);
            Map<String, Object> reconstructed = reconstruct(records.get(i), dataDefaults);

            assertThat(reconstructed.get("id")).isEqualTo(original.id());
            // (2) artifactId restored from id.
            assertThat(reconstructed.get("artifactId")).isEqualTo(original.id());
            assertThat(reconstructed.get("name")).isEqualTo(original.name());
            // (4) qualifiedName recovered (retained verbatim, or restored from the id suffix).
            assertThat(reconstructed.get("qualifiedName")).isEqualTo(original.qualifiedName());
            // (1) hoisted constants restored.
            assertThat(reconstructed.get("kind")).isEqualTo(original.kind());
            assertThat(reconstructed.get("module")).isEqualTo(original.module());
            assertThat(reconstructed.get("moduleSource")).isEqualTo(original.moduleSource().name());
            assertThat(reconstructed.get("matchPhase")).isEqualTo(original.matchPhase().name());
            assertThat(reconstructed.get("confidence")).isEqualTo(original.confidence().name());
            assertThat(reconstructed.get("evidenceAvailable")).isEqualTo(original.evidenceAvailable());
            assertThat(reconstructed.get("rank")).isEqualTo(original.rank());
            // (3) sourceLocation restored from location.path; equals the original flat string.
            assertThat(reconstructed.get("sourceLocation")).isEqualTo(original.location().path());
            assertThat(original.sourceLocation()).isEqualTo(original.location().path());
            // Feature 407: the location's precision keys come back through the two-level merge.
            @SuppressWarnings("unchecked")
            Map<String, Object> location = (Map<String, Object>) reconstructed.get("location");
            assertThat(location.get("startLine")).isEqualTo(original.location().startLine());
            assertThat(location.get("endLine")).isEqualTo(original.location().endLine());
            assertThat(location.get("rangePrecision")).isEqualTo(original.location().rangePrecision().name());
            assertThat(location.get("coordinateSource")).isEqualTo(original.location().coordinateSource().name());
        }
    }

    /** Apply the documented reconstruction steps to one compact record. */
    private Map<String, Object> reconstruct(Map<String, Object> record, Map<String, Object> dataDefaults) {
        // (1) merge {...defaults, ...record}.
        Map<String, Object> out = new LinkedHashMap<>(dataDefaults);
        out.putAll(record);
        // (1b) feature 407, the second level: row.location = {...defaults.location, ...row.location}
        // (a row whose location the hoist emptied, and Rule 1 then removed, merges from {}).
        if (dataDefaults.get("location") instanceof Map<?, ?> defaultLocation) {
            @SuppressWarnings("unchecked")
            Map<String, Object> merged = new LinkedHashMap<>((Map<String, Object>) defaultLocation);
            if (record.get("location") instanceof Map<?, ?> own) {
                @SuppressWarnings("unchecked")
                Map<String, Object> ownLocation = (Map<String, Object>) own;
                merged.putAll(ownLocation);
            }
            out.put("location", merged);
        }
        // (2) artifactId = id.
        out.put("artifactId", out.get("id"));
        // (3) sourceLocation = location.path.
        @SuppressWarnings("unchecked")
        Map<String, Object> location = (Map<String, Object>) out.get("location");
        if (location != null && location.get("path") != null) {
            out.put("sourceLocation", location.get("path"));
        }
        // (4) restore an absent qualifiedName from the id suffix.
        if (!out.containsKey("qualifiedName")) {
            String id = (String) out.get("id");
            int colon = id.indexOf(':');
            out.put("qualifiedName", colon < 0 ? id : id.substring(colon + 1));
        }
        return out;
    }

    // ====== fixtures ======

    private static RankedResult javaMethod(int rank) {
        String id = "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient" + rank + "(Patient)";
        String qn = "org.openmrs.api.impl.PatientServiceImpl#savePatient" + rank + "(Patient)"; // == id suffix
        String path = "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java";
        SourceLocation loc = new SourceLocation(path, 128, 145,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(id, id, "savePatient", qn,
                MatchPhase.EXACT, rank, 0.98, List.of("name"), path,
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("savePatient"), "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static RankedResult springBean(int rank) {
        String path = "api/src/main/java/org/openmrs/api/PatientService.java";
        SourceLocation loc = new SourceLocation(path, 10, 10,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(
                "spring.bean:patientService", "spring.bean:patientService", "patientService",
                "org.openmrs.api.PatientService",
                MatchPhase.EXACT, rank, 0.92, List.of("name"), path,
                true, "Bean id match", Confidence.EXACT,
                List.of("patientService"), "spring.bean", "api", ModuleSource.DECLARED, loc);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        return new AgentNavigationResponse<>(
                "generation-roundtrip", results, results.size() + " result(s)",
                ids, false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(results));
    }
}
