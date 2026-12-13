package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 196 (T006, FR-009 surface (ii)) — OWNS the L4/L5 interaction.
 *
 * <p>Drives {@code searchArtifactsForAgent} over a deterministic fixture index for the plan-D6
 * multi-word args (+ an oversized-page case, a single-oversized-item case, and an empty-result
 * case), serializes the FULL response envelope through a canonical deterministic test serializer,
 * and asserts EXACT byte equality against golden resources committed from the CURRENT (pre-196)
 * implementation.
 *
 * <p><b>Golden regeneration is FORBIDDEN during feature 196</b> — the goldens were captured from
 * the unchanged pre-change implementation (one-time
 * {@code -Der196.regenGoldens=<dir>} capture run) and are the byte-identity referee for the
 * L4 serialize-once + L5 multi-word composition. A mismatch means the optimization must be fixed,
 * never the golden.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchEnvelopeByteIdentityTest {

    private static final String GENERATION_ID = "generation-196";
    private static final String GOLDEN_DIR = "/golden196/";

    private record Case(String label, String query, String kindFilter, int maxResults,
                        int maxResponseSize, Set<String> requiredTokens, Set<String> prohibitedTokens,
                        Set<String> pathFilter, String goldenLabel) {
        Case(String label, String query, String kindFilter, int maxResults) {
            this(label, query, kindFilter, maxResults, 32768, Set.of(), Set.of(), Set.of(), label);
        }

        Case(String label, String query, String kindFilter, int maxResults,
             int maxResponseSize, Set<String> requiredTokens, Set<String> prohibitedTokens) {
            this(label, query, kindFilter, maxResults, maxResponseSize, requiredTokens,
                    prohibitedTokens, Set.of(), label);
        }

        RetrievalControls controls() {
            QueryFilters filters = new QueryFilters(Set.of(), Set.of(), requiredTokens,
                    prohibitedTokens, TestScope.ANY, pathFilter);
            return new RetrievalControls(0.0, maxResults, maxResponseSize, 8, 8, 200, true,
                    Set.of(), Set.of(), null, filters);
        }
    }

    private static final List<Case> CASES = List.of(
            new Case("openmrs-013", "PatientServiceImpl savePatient", "java.method", 5),
            new Case("openmrs-053", "Context getPatientService", "java.method", 5),
            new Case("openmrs-076", "PatientServiceTest createPatient", "test.junit.method", 20),
            new Case("openmrs-079", "OrderServiceTest discontinue", "test.junit.method", 20),
            new Case("openmrs-086", "PatientServiceImpl savePatient", "java.method", 5, 32768,
                    Set.of("PatientServiceImpl", "savePatient"), Set.of()),
            new Case("openmrs-088", "PatientServiceImpl savePatient", "java.method", 10, 32768,
                    Set.of(), Set.of("DAO")),
            new Case("shopizer-008", "ProductApi create", "spring.endpoint", 5),
            new Case("shopizer-039", "DataUtilsTest getWeight", "test.junit.method", 10),
            // L4 boundary shapes:
            new Case("oversized-page", "OrderServiceTest discontinue", "test.junit.method", 20, 600,
                    Set.of(), Set.of()),
            new Case("single-oversized-item", "OrderServiceTest discontinue", "test.junit.method", 20, 120,
                    Set.of(), Set.of()),
            new Case("empty-result", "Zzzz qqqq", null, 20),
            // Feature 226 (AC3/AC7): pathFilter PRESENT + results returned (non-triggering hot path).
            // Same query/kind as shopizer-008, scoped to a pathFilter that RETAINS the single matched
            // row (shop/**). The path-exclusion probe must NOT run and NEITHER carrier may change, so
            // the served envelope is byte-identical to the pre-feature shopizer-008 golden (which was
            // captured with NO pathFilter). Reuses that committed golden — no regeneration.
            new Case("shopizer-008-pathfilter-results", "ProductApi create", "spring.endpoint", 5,
                    32768, Set.of(), Set.of(), Set.of("shop/**"), "shopizer-008"));

    private RetrievalService service;

    @BeforeAll
    void setUp() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(fixtureArtifacts(), GENERATION_ID);
        service = new RetrievalService(null, lucene, null, new GraphSnapshotStore(),
                new IndexingManifestStore(), Path.of("."));
    }

    @Test
    void allEnvelopesAreByteIdenticalToThePreChangeGoldens() throws IOException {
        String regenDir = System.getProperty("er196.regenGoldens");
        for (Case c : CASES) {
            AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                    c.query(), c.kindFilter(), null, c.controls(), null);
            byte[] actual = without516SummarySuffix(response, canonical(response)).getBytes(StandardCharsets.UTF_8);
            if (regenDir != null && !regenDir.isBlank()) {
                Path target = Path.of(regenDir).resolve(c.label() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, actual);
                continue;
            }
            byte[] expected = golden(c.goldenLabel());
            assertThat(actual)
                    .as("served envelope bytes for case %s (query '%s', golden '%s')",
                            c.label(), c.query(), c.goldenLabel())
                    .isEqualTo(expected);
        }
        assertThat(regenDir).as("golden regeneration mode must never run in the suite").isNull();
    }

    /**
     * Feature 516 (T015): these goldens predate the marked-page summary suffix. The suffix must exist iff the
     * response carries 507's marker (its grounding or its resolve pointer); it is then removed from the one
     * {@code summary=} line. A marked case with a GRAPH row would also change the confidence lines, which this
     * strip does not restore, so it is refused rather than compared.
     */
    private static String without516SummarySuffix(AgentNavigationResponse<RankedResult> response, String dump) {
        String suffix = "; none is named by the request (noExactMatch)";
        boolean marked = response.queryGrounding() != null || response.refinementHints().stream()
                .anyMatch(hint -> io.effective.retrieval.core.api.model.SearchDiagnosticCodes.NO_EXACT_MATCH
                        .equals(hint.reason()));
        assertThat(response.summary().endsWith(suffix)).as("516: the summary suffix exists iff the page is marked")
                .isEqualTo(marked);
        if (!marked) {
            return dump;
        }
        assertThat(response.data()).as("516: a marked case with a GRAPH row changes its confidence lines too")
                .noneMatch(row -> row.matchPhase() == io.effective.retrieval.core.api.model.MatchPhase.GRAPH);
        String line = "summary=" + response.summary() + "\n";
        assertThat(dump.indexOf(line)).as("one summary line").isEqualTo(dump.lastIndexOf(line)).isNotNegative();
        String stripped = response.summary().substring(0, response.summary().length() - suffix.length());
        return dump.replace(line, "summary=" + stripped + "\n");
    }

    @Test
    void oversizedPageGoldenActuallyExercisesTheRemoveLastLoop() {
        Case c = CASES.stream().filter(x -> x.label().equals("oversized-page")).findFirst().orElseThrow();
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                c.query(), c.kindFilter(), null, c.controls(), null);
        assertThat(response.truncated()).isTrue();
        assertThat(response.data()).isNotEmpty();
        assertThat(response.diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    @Test
    void singleOversizedItemGoldenActuallyEmptiesThePage() {
        Case c = CASES.stream().filter(x -> x.label().equals("single-oversized-item")).findFirst().orElseThrow();
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                c.query(), c.kindFilter(), null, c.controls(), null);
        assertThat(response.truncated()).isTrue();
        assertThat(response.data()).isEmpty();
    }

    private static byte[] golden(String label) throws IOException {
        try (InputStream in = SearchEnvelopeByteIdentityTest.class
                .getResourceAsStream(GOLDEN_DIR + label + ".golden")) {
            if (in == null) {
                throw new IllegalStateException("Missing committed golden for case " + label
                        + " — goldens are captured ONCE pre-change and regeneration is forbidden");
            }
            return in.readAllBytes();
        }
    }

    // ------------------------------------------------------------------ canonical serializer

    /**
     * Deterministic canonical text rendering of EVERY envelope field (maps key-sorted, doubles via
     * {@link Double#toString}). The exact-byte contract surface for FR-009(ii).
     */
    static String canonical(AgentNavigationResponse<RankedResult> response) {
        StringBuilder sb = new StringBuilder();
        sb.append("generationId=").append(response.generationId()).append('\n');
        sb.append("summary=").append(response.summary()).append('\n');
        sb.append("truncated=").append(response.truncated()).append('\n');
        sb.append("responseSizeBytes=").append(response.responseSizeBytes()).append('\n');
        sb.append("followupHandles=").append(response.followupHandles()).append('\n');
        sb.append("diagnostics=").append(response.diagnostics()).append('\n');
        ContinuationMetadata cont = response.continuation();
        if (cont == null) {
            sb.append("continuation=null\n");
        } else {
            sb.append("continuation.cursor=").append(cont.cursor()).append('\n');
            sb.append("continuation.offset=").append(cont.offset()).append('\n');
            sb.append("continuation.followupQuery=").append(cont.followupQuery()).append('\n');
            sb.append("continuation.narrowingHints=").append(cont.narrowingHints()).append('\n');
            sb.append("continuation.hasMore=").append(cont.hasMore()).append('\n');
            sb.append("continuation.diagnostics=").append(cont.diagnostics()).append('\n');
        }
        ResponseConfidence confidence = response.responseConfidence();
        sb.append("responseConfidence.highest=").append(confidence.highest()).append('\n');
        sb.append("responseConfidence.lowest=").append(confidence.lowest()).append('\n');
        sb.append("responseConfidence.countsByBand=")
                .append(new TreeMap<>(confidence.countsByBand())).append('\n');
        for (int i = 0; i < response.refinementHints().size(); i++) {
            RefinementHint hint = response.refinementHints().get(i);
            sb.append("refinementHints[").append(i).append("].reason=").append(hint.reason()).append('\n');
            sb.append("refinementHints[").append(i).append("].suggestedPatch=")
                    .append(canonicalPatch(hint.suggestedPatch())).append('\n');
            sb.append("refinementHints[").append(i).append("].expectedEffect=")
                    .append(hint.expectedEffect()).append('\n');
        }
        PageInfo page = response.pageInfo();
        if (page == null) {
            sb.append("pageInfo=null\n");
        } else {
            sb.append("pageInfo.total=").append(page.total()).append('\n');
            sb.append("pageInfo.returned=").append(page.returned()).append('\n');
            sb.append("pageInfo.hasMore=").append(page.hasMore()).append('\n');
            sb.append("pageInfo.omittedCount=").append(page.omittedCount()).append('\n');
            sb.append("pageInfo.cursor=").append(page.cursor()).append('\n');
            sb.append("pageInfo.byteEstimate=").append(page.byteEstimate()).append('\n');
            sb.append("pageInfo.tokenEstimate=").append(page.tokenEstimate()).append('\n');
        }
        for (int i = 0; i < response.data().size(); i++) {
            RankedResult r = response.data().get(i);
            String p = "data[" + i + "].";
            sb.append(p).append("id=").append(r.id()).append('\n');
            sb.append(p).append("artifactId=").append(r.artifactId()).append('\n');
            sb.append(p).append("name=").append(r.name()).append('\n');
            sb.append(p).append("qualifiedName=").append(r.qualifiedName()).append('\n');
            sb.append(p).append("matchPhase=").append(r.matchPhase()).append('\n');
            sb.append(p).append("rank=").append(r.rank()).append('\n');
            sb.append(p).append("score=").append(Double.toString(r.score())).append('\n');
            sb.append(p).append("matchedFields=").append(r.matchedFields()).append('\n');
            sb.append(p).append("sourceLocation=").append(r.sourceLocation()).append('\n');
            sb.append(p).append("evidenceAvailable=").append(r.evidenceAvailable()).append('\n');
            sb.append(p).append("explanation=").append(r.explanation()).append('\n');
            sb.append(p).append("confidence=").append(r.confidence()).append('\n');
            sb.append(p).append("matchedTokens=").append(r.matchedTokens()).append('\n');
            sb.append(p).append("kind=").append(r.kind()).append('\n');
            sb.append(p).append("module=").append(r.module()).append('\n');
            sb.append(p).append("moduleSource=").append(r.moduleSource()).append('\n');
            SourceLocation loc = r.location();
            if (loc == null) {
                sb.append(p).append("location=null\n");
            } else {
                sb.append(p).append("location.path=").append(loc.path()).append('\n');
                sb.append(p).append("location.startLine=").append(loc.startLine()).append('\n');
                sb.append(p).append("location.endLine=").append(loc.endLine()).append('\n');
                sb.append(p).append("location.rangePrecision=").append(loc.rangePrecision()).append('\n');
                sb.append(p).append("location.coordinateSource=").append(loc.coordinateSource()).append('\n');
            }
            sb.append(p).append("contentMatch=").append(r.contentMatch()).append('\n');
        }
        return sb.toString();
    }

    private static String canonicalPatch(Map<String, Object> patch) {
        try {
            return new TreeMap<>(patch).toString();
        } catch (RuntimeException ex) {
            return String.valueOf(patch);
        }
    }

    // ------------------------------------------------------------------ fixture (frozen copy)

    /**
     * A FROZEN copy of the multi-word slice of the lucene-module {@code ParityCorpus} fixture.
     * Deliberately duplicated, not shared: the goldens below were captured against EXACTLY these
     * artifacts, so this list must never drift with later corpus edits.
     */
    private static List<Artifact> fixtureArtifacts() {
        return List.of(
                artifact("java.class:org.openmrs.api.impl.PatientServiceImpl", "java.class", "api",
                        "PatientServiceImpl", "org.openmrs.api.impl.PatientServiceImpl",
                        "PatientServiceImpl savePatient getPatient patient service impl",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                        "java.method", "api", "savePatient",
                        "org.openmrs.api.impl.PatientServiceImpl#savePatient",
                        "savePatient PatientServiceImpl patient save",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.impl.PatientServiceImpl#getPatient(Integer)",
                        "java.method", "api", "getPatient",
                        "org.openmrs.api.impl.PatientServiceImpl#getPatient",
                        "getPatient PatientServiceImpl patient get",
                        "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java"),
                artifact("java.method:org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient(Patient)",
                        "java.method", "api", "savePatient",
                        "org.openmrs.api.db.hibernate.HibernatePatientDAO#savePatient",
                        "savePatient HibernatePatientDAO DAO patient save dao",
                        "api/src/main/java/org/openmrs/api/db/hibernate/HibernatePatientDAO.java"),
                artifact("java.class:org.openmrs.api.context.Context", "java.class", "api",
                        "Context", "org.openmrs.api.context.Context",
                        "Context getPatientService getService context service locator",
                        "api/src/main/java/org/openmrs/api/context/Context.java"),
                artifact("java.method:org.openmrs.api.context.Context#getPatientService()",
                        "java.method", "api", "getPatientService",
                        "org.openmrs.api.context.Context#getPatientService",
                        "getPatientService Context patient service get",
                        "api/src/main/java/org/openmrs/api/context/Context.java"),
                artifact("java.method:org.openmrs.api.context.support.ServiceHolder#getPatientServiceHolder()",
                        "java.method", "api", "getPatientServiceHolder",
                        "org.openmrs.api.context.support.ServiceHolder#getPatientServiceHolder",
                        "getPatientServiceHolder holder",
                        "api/src/main/java/org/openmrs/api/context/support/ServiceHolder.java"),
                artifact("test.junit.method:org.openmrs.api.PatientServiceTest#createPatient()",
                        "test.junit.method", "api", "createPatient",
                        "org.openmrs.api.PatientServiceTest#createPatient",
                        "createPatient PatientServiceTest create patient test",
                        "api/src/test/java/org/openmrs/api/PatientServiceTest.java"),
                artifact("test.junit.method:org.openmrs.api.OrderServiceTest#discontinue()",
                        "test.junit.method", "api", "discontinue",
                        "org.openmrs.api.OrderServiceTest#discontinue",
                        "discontinue OrderServiceTest order test",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"),
                artifact("test.junit.method:org.openmrs.api.OrderServiceTest#discontinueOrder()",
                        "test.junit.method", "api", "discontinueOrder",
                        "org.openmrs.api.OrderServiceTest#discontinueOrder",
                        "discontinueOrder OrderServiceTest order test",
                        "api/src/test/java/org/openmrs/api/OrderServiceTest.java"),
                artifact("test.junit.method:com.orderservicetest.util.HelperTest#format()",
                        "test.junit.method", "api", "format",
                        "com.orderservicetest.util.HelperTest#format",
                        "format helper test",
                        "api/src/test/java/com/orderservicetest/util/HelperTest.java"),
                artifact("spring.endpoint:POST /api/v1/private/product", "spring.endpoint", "shop",
                        "ProductApi.create", "com.salesmanager.shop.api.ProductApi#create",
                        "ProductApi create product api endpoint POST",
                        "shop/src/main/java/com/salesmanager/shop/api/ProductApi.java"),
                artifact("test.junit.method:com.salesmanager.test.DataUtilsTest#getWeight()",
                        "test.junit.method", "shop", "getWeight",
                        "com.salesmanager.test.DataUtilsTest#getWeight",
                        "getWeight DataUtilsTest weight data utils test",
                        "shop/src/test/java/com/salesmanager/test/DataUtilsTest.java"));
    }

    private static Artifact artifact(String id, String kind, String module, String name,
            String qualifiedName, String searchableText, String sourceLocation) {
        Evidence evidence = new Evidence("test-fixture", sourceLocation, 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, kind, module, name, qualifiedName, "summary for " + name,
                searchableText, sourceLocation, Map.of(), "test-fixture", GENERATION_ID, List.of(evidence));
    }
}
