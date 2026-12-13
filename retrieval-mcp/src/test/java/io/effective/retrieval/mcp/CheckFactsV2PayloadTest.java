package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.FactResponseBounderTest.JSON;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.CheckFactsTool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T021; FR-001, FR-007, FR-010, contracts/check-facts-v2.md): the two new result keys as {@code toPayload}
 * renders them, their order and presence, and their conformance to the served {@code check_facts} schema.
 *
 * <p>Placed in this package (not beside {@code CheckFactsToolTest}) so it can use the package-private schema validator.
 */
class CheckFactsV2PayloadTest {

    private static final String SVC = "java.class:org.openmrs.api.impl.PatientServiceImpl";
    private static final String DAO = "java.method:org.openmrs.api.db.PatientDAO#save(Patient)";
    private static final String TABLE = "db.table:patient";

    private static final ClaimEvidence CALL_SITE = ClaimEvidence.source("java-source", "api/PatientServiceImpl.java",
            88, 88);
    private static final ClaimEvidence NO_LOCATION = ClaimEvidence.structural("link carries no source location");

    private static final String MEMBER_MISS = "subject 'PatientService#savePatinet' is absent from the index; owner "
            + "'PatientService' resolved, but only members declared on it are indexed, so inherited, generated or "
            + "unindexed members are not checked";

    // ===== fixtures: the contract's examples =====

    static ClaimResult confirmedReach() {
        FactClaim claim = new FactClaim(ClaimPredicate.REACHES, ClaimReference.of("PatientServiceImpl"),
                ClaimReference.of("patient", "db.table"), null, List.of(), null, null, null);
        return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(TABLE),
                List.of(ClaimEvidence.source("jdbc", "api/PatientDAO.java", 40, 40)), "reached at depth 2 via writes",
                claim.subject().resolvedAs(ClaimReference.Resolution.INFERRED, 1, SVC),
                claim.object().resolvedAs(ClaimReference.Resolution.EXACT, 1, TABLE))
                .withWitnessPath(List.of(new WitnessHop(SVC, DAO, "calls", CALL_SITE),
                        new WitnessHop(DAO, TABLE, "writes", NO_LOCATION)));
    }

    static ClaimResult memberMiss() {
        FactClaim claim = new FactClaim(ClaimPredicate.EXISTS, ClaimReference.of("PatientService#savePatinet"), null,
                null, List.of(), null, null, null);
        return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural(MEMBER_MISS)), MEMBER_MISS,
                claim.subject().resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null), null)
                .withCandidates(List.of(new ClaimCandidate("java.method:org.openmrs.api.PatientService#savePatient(Patient)",
                        "org.openmrs.api.PatientService#savePatient(Patient)", "java.method", 1)));
    }

    static ClaimResult selfReach() {
        FactClaim claim = new FactClaim(ClaimPredicate.REACHES, ClaimReference.of(SVC), ClaimReference.of(SVC), null,
                List.of(), null, null, null);
        ClaimReference echo = ClaimReference.of(SVC).resolvedAs(ClaimReference.Resolution.EXACT, 1, SVC);
        return new ClaimResult(claim, ClaimVerdict.CONFIRMED, null, List.of(SVC), List.of(CALL_SITE),
                "subject and object are the same artifact: reached at depth 0", echo, echo)
                .withWitnessPath(List.of());
    }

    static ClaimBatchResult batch(ClaimResult... results) {
        List<ClaimResult> list = List.of(results);
        return new ClaimBatchResult(list, ClaimBatchResult.rollupOf(list), 0, ClaimPredicate.VOCABULARY_VERSION,
                "FRESH", "g", List.of(), ClaimBatchResult.MANDATORY_CAVEAT);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(ClaimBatchResult batch) {
        return (List<Map<String, Object>>) CheckFactsTool.toPayload(batch).get("results");
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> ref(String ref, String kind, String resolution, int total, String id) {
        return map("ref", ref, "kind", kind, "resolution", resolution, "candidatesTotal", total, "resolvedId", id);
    }

    // ===== exact payloads =====

    @Test
    void aConfirmedReachRendersItsHopsAfterTheObjectWithBothEvidenceShapes() {
        Map<String, Object> row = rows(batch(confirmedReach())).getFirst();
        assertThat(row).isEqualTo(map(
                "predicate", "reaches", "verdict", "confirmed", "witnesses", List.of(TABLE),
                "evidence", List.of(map("structural", false, "producer", "jdbc", "sourcePath", "api/PatientDAO.java",
                        "lineStart", 40, "lineEnd", 40)),
                "reason", "reached at depth 2 via writes",
                "subject", ref("PatientServiceImpl", null, "INFERRED", 1, SVC),
                "object", ref("patient", "db.table", "EXACT", 1, TABLE),
                "witnessPath", List.of(
                        map("from", SVC, "to", DAO, "type", "calls", "evidence", map("structural", false,
                                "producer", "java-source", "sourcePath", "api/PatientServiceImpl.java",
                                "lineStart", 88, "lineEnd", 88)),
                        map("from", DAO, "to", TABLE, "type", "writes", "evidence",
                                map("structural", true, "detail", "link carries no source location")))));
        assertThat(new ArrayList<>(row.keySet())).containsExactly("predicate", "verdict", "witnesses", "evidence",
                "reason", "subject", "object", "witnessPath");
    }

    @Test
    void aMemberMissRendersItsCandidatesAfterTheSubjectWhenThereIsNoObject() {
        Map<String, Object> row = rows(batch(memberMiss())).getFirst();
        assertThat(row).isEqualTo(map(
                "predicate", "exists", "verdict", "subject-not-found", "witnesses", List.of(),
                "evidence", List.of(map("structural", true, "detail", MEMBER_MISS)),
                "reason", MEMBER_MISS,
                "subject", ref("PatientService#savePatinet", null, "UNRESOLVED", 0, null),
                "candidates", List.of(map("id", "java.method:org.openmrs.api.PatientService#savePatient(Patient)",
                        "qualifiedName", "org.openmrs.api.PatientService#savePatient(Patient)", "kind", "java.method",
                        "distance", 1))));
        assertThat(new ArrayList<>(row.keySet())).containsExactly("predicate", "verdict", "witnesses", "evidence",
                "reason", "subject", "candidates");
    }

    @Test
    void aSelfReachCarriesAnEmptyPathInThePayloadAndTheWireCompactsItAway() {
        Map<String, Object> row = rows(batch(selfReach())).getFirst();
        assertThat(row).containsEntry("witnessPath", List.of());
        // ResponseJson rule 1 (absent == empty): on the wire a confirmed reaches without witnessPath IS the self-reach.
        JsonNode wire = parse(ResponseJson.toJson(CheckFactsTool.toPayload(batch(selfReach())))).path("results").get(0);
        assertThat(wire.has("witnessPath")).isFalse();
        assertThat(wire.path("verdict").asText()).isEqualTo("confirmed");
    }

    @Test
    void noOtherResultEverCarriesEitherKey() {
        FactClaim hasKind = new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of("a"), null, null, List.of(),
                "java.class", null, null);
        ClaimReference echo = ClaimReference.of("a").resolvedAs(ClaimReference.Resolution.EXACT, 1, "java.class:a");
        List<ClaimResult> others = new ArrayList<>();
        for (ClaimVerdict v : ClaimVerdict.values()) {
            others.add(new ClaimResult(hasKind, v, v == ClaimVerdict.NOT_IN_GRAPH ? NegativeClaimPosture.OPEN : null,
                    List.of(), List.of(NO_LOCATION), "because", echo, null));
        }
        FactClaim reach = confirmedReach().claim();
        others.add(new ClaimResult(reach, ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN, List.of(),
                List.of(NO_LOCATION), "no path found", echo, echo));
        others.add(new ClaimResult(reach, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(), List.of(NO_LOCATION),
                "subject 'x' is absent from the index", echo, null)); // a miss with nothing within distance 2
        for (Map<String, Object> row : rows(batch(others.toArray(ClaimResult[]::new)))) {
            assertThat(row).doesNotContainKeys("witnessPath", "candidates");
        }
    }

    // ===== the served schema (398 conformance) =====

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static JsonNode wire(ClaimResult... results) {
        return parse(ResponseJson.toJson(CheckFactsTool.toPayload(batch(results))));
    }

    @Test
    void everyContractExampleValidatesAgainstTheServedSchema() {
        assertThat(FactResponseSchemaTest.matches(wire(confirmedReach()))).isTrue();
        assertThat(FactResponseSchemaTest.matches(wire(memberMiss()))).isTrue();
        assertThat(FactResponseSchemaTest.matches(wire(selfReach()))).isTrue();
        assertThat(FactResponseSchemaTest.matches(wire(confirmedReach(), memberMiss(), selfReach()))).isTrue();
        // The uncompacted payload too: its self-reach carries witnessPath [] and must still conform.
        assertThat(FactResponseSchemaTest.matches(JSON.valueToTree(CheckFactsTool.toPayload(batch(selfReach())))))
                .isTrue();
    }

    @Test
    void aCandidateWithoutAQualifiedNameIsServedWithoutTheKeyAndStillValidates() {
        // Opus diff r1 I-2: Artifact.qualifiedName is nullable and Rule 1 strips the null, so the schema must not
        // require the key; kind is never null (Artifact requires it) and stays required.
        FactClaim claim = new FactClaim(ClaimPredicate.EXISTS, ClaimReference.of("patinet"), null, null, List.of(),
                null, null, null);
        ClaimResult miss = new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural("subject 'patinet' is absent from the index")),
                "subject 'patinet' is absent from the index",
                claim.subject().resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null), null)
                .withCandidates(List.of(new ClaimCandidate("db.table:patient", null, "db.table", 1)));
        JsonNode out = wire(miss);
        JsonNode candidate = out.path("results").get(0).path("candidates").get(0);
        assertThat(candidate.has("qualifiedName")).isFalse();
        assertThat(candidate.path("kind").textValue()).isEqualTo("db.table");
        assertThat(FactResponseSchemaTest.matches(out)).isTrue();
        ObjectNode noKind = out.deepCopy();
        ((ObjectNode) noKind.path("results").get(0).path("candidates").get(0)).remove("kind");
        assertThat(FactResponseSchemaTest.matches(noKind)).as("candidate without kind").isFalse();
    }

    @Test
    void theSchemaRejectsEachShapeViolation() {
        JsonNode good = wire(confirmedReach(), memberMiss());
        assertThat(FactResponseSchemaTest.matches(good)).isTrue();

        ObjectNode longPath = good.deepCopy();
        ArrayNode hops = (ArrayNode) longPath.path("results").get(0).path("witnessPath");
        while (hops.size() < 11) {
            hops.add(hops.get(0).deepCopy());
        }
        assertThat(FactResponseSchemaTest.matches(longPath)).as("11 hops").isFalse();

        // Hop keys are typed, not required: platform Rule 3 hoists keys shared by 8+ hops into witnessPathDefaults.
        ObjectNode hopTypeNotText = good.deepCopy();
        ((ObjectNode) hopTypeNotText.path("results").get(0).path("witnessPath").get(0)).put("type", 7);
        assertThat(FactResponseSchemaTest.matches(hopTypeNotText)).as("hop type not a string").isFalse();

        ObjectNode badHopDefaults = good.deepCopy();
        ((ObjectNode) badHopDefaults.path("results").get(0)).putObject("witnessPathDefaults").put("type", 7);
        assertThat(FactResponseSchemaTest.matches(badHopDefaults)).as("witnessPathDefaults.type not a string")
                .isFalse();

        ObjectNode badHopEvidence = good.deepCopy();
        ((ObjectNode) badHopEvidence.path("results").get(0).path("witnessPath").get(0).path("evidence"))
                .put("structural", "no");
        assertThat(FactResponseSchemaTest.matches(badHopEvidence)).as("hop evidence not boolean").isFalse();

        ObjectNode emptyCandidates = good.deepCopy();
        ((ObjectNode) emptyCandidates.path("results").get(1)).putArray("candidates");
        assertThat(FactResponseSchemaTest.matches(emptyCandidates)).as("candidates []").isFalse();

        ObjectNode fourCandidates = good.deepCopy();
        ArrayNode list = (ArrayNode) fourCandidates.path("results").get(1).path("candidates");
        while (list.size() < 4) {
            list.add(list.get(0).deepCopy());
        }
        assertThat(FactResponseSchemaTest.matches(fourCandidates)).as("4 candidates").isFalse();

        ObjectNode farCandidate = good.deepCopy();
        ((ObjectNode) farCandidate.path("results").get(1).path("candidates").get(0)).put("distance", 3);
        assertThat(FactResponseSchemaTest.matches(farCandidate)).as("distance 3").isFalse();

        ObjectNode candidateWithoutId = good.deepCopy();
        ((ObjectNode) candidateWithoutId.path("results").get(1).path("candidates").get(0)).remove("id");
        assertThat(FactResponseSchemaTest.matches(candidateWithoutId)).as("candidate without id").isFalse();
    }

    @Test
    void hoistedDefaultsCarryingBothKeysValidateAndAreTypeChecked() {
        JsonNode out = wire(confirmedReach(), confirmedReach(), memberMiss());
        ObjectNode hoisted = out.deepCopy();
        ObjectNode defaults = hoisted.putObject("resultsDefaults");
        defaults.set("witnessPath", out.path("results").get(0).path("witnessPath"));
        defaults.set("candidates", out.path("results").get(2).path("candidates"));
        assertThat(FactResponseSchemaTest.matches(hoisted)).isTrue();
        ((ObjectNode) hoisted.path("resultsDefaults")).putArray("candidates");
        assertThat(FactResponseSchemaTest.matches(hoisted)).as("hoisted candidates []").isFalse();
    }

    @Test
    void aLongPathHoistsItsSharedHopKeysOnTheWireAndStillValidates() {
        List<WitnessHop> hops = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            hops.add(new WitnessHop("n" + i, "n" + (i + 1), "calls",
                    ClaimEvidence.source("java-source", "src/N" + i + ".java", i + 1, i + 1)));
        }
        ClaimResult longReach = new ClaimResult(confirmedReach().claim(), ClaimVerdict.CONFIRMED, null,
                List.of("n10"), List.of(CALL_SITE), "reached at depth 10 via calls", confirmedReach().subject(),
                confirmedReach().object()).withWitnessPath(hops);
        JsonNode row = wire(longReach).path("results").get(0);
        assertThat(row.path("witnessPathDefaults").path("type").asText()).isEqualTo("calls");
        assertThat(row.path("witnessPath").get(0).has("type")).isFalse();
        assertThat(FactResponseSchemaTest.matches(wire(longReach))).isTrue();
    }

    @Test
    void theInputEnumAcceptsExists() {
        JsonNode predicate = ServedSchemas.served().inputSchema("check_facts")
                .at("/properties/claims/items/properties/predicate/enum");
        List<String> tokens = new ArrayList<>();
        predicate.forEach(t -> tokens.add(t.asText()));
        assertThat(String.join(", ", tokens)).isEqualTo(ClaimPredicate.acceptedTokens());
    }
}
