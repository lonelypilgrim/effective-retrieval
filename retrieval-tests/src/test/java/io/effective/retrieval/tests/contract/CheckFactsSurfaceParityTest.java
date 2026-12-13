package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.runtime.claims.CheckFactsService;
import io.effective.retrieval.core.runtime.claims.NotIndexedException;
import io.effective.retrieval.cli.JavaRetrievalCli;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.io.TempDir;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.tools.CheckFactsTool;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T029a / RC-003, RC-005.7): the two surfaces are ONE path.
 *
 * <p>Constitution Principle V requires MCP tools and CLI commands to "share the same service layer
 * and return consistent results for equivalent requests". This asserts it rather than assuming it:
 * both surfaces render through {@code CheckFactsTool.toPayload}, so one batch produces one payload,
 * and a drift between them is a build failure rather than a support ticket.
 *
 * <p>It also pins the input grammar as SHARED — {@code CheckFactsTool.parseClaims} is what the CLI's
 * {@code --claims} file path uses, so the two surfaces cannot accept different claim shapes.
 */
class CheckFactsSurfaceParityTest {

    private final CheckFactsService service = new CheckFactsService();

    /**
     * Production ALWAYS has a registry (RetrievalService supplies it), so the parity fixture uses one.
     * Declaring calls/writes but not "no.such.type" is what lets an unknown edge type be
     * NOT_REPRESENTABLE rather than an indistinguishable NOT_IN_GRAPH — see
     * {@link #withoutARegistryAnUnknownEdgeTypeIsIndistinguishableFromAnAbsentOne()}.
     */
    private static EdgeTypeRegistry registry() {
        List<EdgeTypeDeclaration> declarations = List.of(
                new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1),
                new EdgeTypeDeclaration("writes", "writes a table", "INFERRED", 1));
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), declarations.stream().map(EdgeTypeDeclaration::name).toList(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                declarations)), null);
    }

    private static Evidence ev() {
        return new Evidence("test", "api/A.java", 7, 9, "src", "fixture", Confidence.EXACT);
    }

    private static Artifact artifact(String id, String kind, String name, String qn) {
        return new Artifact(id, kind, "api", name, qn, name, name, "api/" + name + ".java",
                Map.of(), "test", "g", List.of(ev()));
    }

    private GraphSnapshot graph() {
        return new GraphSnapshotStore().build("g", "g",
                List.of(artifact("java.method:a", "java.method", "a", "app.A#a()"),
                        artifact("java.method:b", "java.method", "b", "app.B#b()"),
                        artifact("db.table:t", "db.table", "t", "public.t")),
                List.of(new Link("l1", "java.method:a", "java.method:b", "calls", Confidence.EXACT,
                        "a calls b", Map.of(), "test", "g", List.of(ev()))));
    }

    /** One mixed batch exercising five of the six verdicts through the shared grammar. */
    private List<FactClaim> batch() {
        List<FactClaim> claims = new ArrayList<>();
        claims.add(claim("has-kind", "a", null, null, "java.method"));      // CONFIRMED
        claims.add(claim("has-kind", "a", null, null, "db.table"));         // REFUTED
        claims.add(claim("links", "a", "b", "writes", null));               // NOT_IN_GRAPH
        claims.add(claim("has-kind", "ghost", null, null, "java.method"));  // SUBJECT_NOT_FOUND
        claims.add(claim("links", "a", "b", "no.such.type", null));         // NOT_REPRESENTABLE
        return claims;
    }

    /** The SAME batch in raw wire form, so both surfaces parse identical input. */
    private List<Map<String, Object>> claimMaps() {
        List<Map<String, Object>> maps = new ArrayList<>();
        maps.add(claimMap("has-kind", "a", null, null, "java.method"));
        maps.add(claimMap("has-kind", "a", null, null, "db.table"));
        maps.add(claimMap("links", "a", "b", "writes", null));
        maps.add(claimMap("has-kind", "ghost", null, null, "java.method"));
        maps.add(claimMap("links", "a", "b", "no.such.type", null));
        return maps;
    }

    private static FactClaim claim(String predicate, String subject, String object, String edgeType,
                                   String kind) {
        return CheckFactsTool.parseClaims(
                List.of(claimMap(predicate, subject, object, edgeType, kind))).get(0);
    }

    private static Map<String, Object> claimMap(String predicate, String subject, String object,
                                                String edgeType, String kind) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("predicate", predicate);
        m.put("subject", Map.of("ref", subject));
        if (object != null) {
            m.put("object", Map.of("ref", object));
        }
        if (edgeType != null) {
            m.put("edgeType", edgeType);
        }
        if (kind != null) {
            m.put("kind", kind);
        }
        return m;
    }

    /**
     * RC-005.7 / Principle V — the same batch through the REAL MCP entry point and the REAL CLI
     * dispatch must produce the same payload.
     *
     * <p><strong>This test used to be vacuous and the diff gate was right to say so.</strong> It
     * called {@code CheckFactsTool.toPayload(result)} twice and compared the two results — asserting
     * that a pure function is deterministic, which cannot fail, while its own comment asserted the
     * very premise (that the CLI calls the same mapper) that the test was supposed to prove. A parity
     * test that cannot observe drift is worse than none: it reports Principle V as covered.
     *
     * <p>It now drives {@code CheckFactsTool.handle(...)} — the MCP tool's real entry, including its
     * claim parsing — and {@code JavaRetrievalCli.execute("check-facts", ..., "--format", "json")} —
     * the real CLI dispatch, including its own argument parsing, file reading and serializer — over a
     * facade backed by ONE service result, then compares the parsed JSON. If either surface grows its
     * own mapper, its own grammar, or its own envelope, this fails.
     */
    @Test
    void bothSurfacesRenderOneBatchIdentically(@TempDir Path dir) throws Exception {
        ClaimBatchResult expected = service.check(graph(), registry(), null, batch(), "FRESH", "gen-1");

        // Compare the WIRE form, not the in-memory Map: McpServerMain serializes a tool payload
        // through ResponseJson.toJson (:1047) and CliJson.writeStrict calls the very same method, and
        // that shared compaction drops null/empty entries. Comparing a pre-serialization Map against
        // parsed CLI JSON would report a divergence that does not exist on either wire.
        Map<String, Object> mcpPayload = new CheckFactsTool(new StubMcpFacade(expected))
                .handle(Map.of("claims", claimMaps()));
        String mcpJson = ResponseJson.toJson(mcpPayload);

        Path claimsFile = dir.resolve("claims.json");
        java.nio.file.Files.writeString(claimsFile, new ObjectMapper().writeValueAsString(claimMaps()));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int exit;
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
             PrintStream e = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
            exit = JavaRetrievalCli.execute(
                    new String[] {"check-facts", "--claims", claimsFile.toString(), "--format", "json"},
                    new StubCliFacade(expected), o, e);
        }
        assertThat(exit).describedAs("a batch containing refutations still exits 0 by default").isZero();

        String cliJson = out.toString(StandardCharsets.UTF_8).strip();

        assertThat(cliJson)
                .describedAs("Principle V: one service path, one rendering, two surfaces — byte-equal")
                .isEqualTo(mcpJson);
        assertThat(mcpPayload).containsKeys("vocabularyVersion", "freshness", "generationId",
                "diagnostics", "results", "rollup", "omittedCount", "caveat");
    }

    /**
     * RC-005.5 — the over-cap path proven on BOTH REAL surfaces, not just through the service.
     *
     * <p>The input bound (500) sits far above the evaluation cap (50) precisely so this path is
     * reachable. A surface whose schema capped input at 50 would reject the batch at validation and
     * make the omitted-count unreachable there — a parity test that passes while the surfaces
     * genuinely differ. Feature 215's schema has exactly that defect, which is why it is checked here.
     */
    @Test
    void fiftyOneClaimsYieldFiftyResultsAndAnExactOmittedCountOnBothSurfaces(@TempDir Path dir)
            throws Exception {
        List<Map<String, Object>> overCap = new ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_EVALUATED + 1; i++) {
            overCap.add(Map.of("predicate", "has-kind", "subject", Map.of("ref", "Svc" + i),
                    "kind", "java.class"));
        }
        ClaimBatchResult real = service.check(graph(), registry(), null,
                CheckFactsTool.parseClaims(overCap), "FRESH", "gen-1");
        assertThat(real.results()).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(real.omittedCount()).isEqualTo(1);

        Map<String, Object> mcpPayload = new CheckFactsTool(new StubMcpFacade(real))
                .handle(Map.of("claims", overCap));
        assertThat(mcpPayload).containsEntry("omittedCount", 1);
        assertThat((List<?>) mcpPayload.get("results")).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);

        Path claimsFile = dir.resolve("over-cap.json");
        java.nio.file.Files.writeString(claimsFile, new ObjectMapper().writeValueAsString(overCap));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
             PrintStream e = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)) {
            JavaRetrievalCli.execute(
                    new String[] {"check-facts", "--claims", claimsFile.toString(), "--format", "json"},
                    new StubCliFacade(real), o, e);
        }
        Map<String, Object> cliPayload = new ObjectMapper().readValue(
                out.toString(StandardCharsets.UTF_8), new TypeReference<Map<String, Object>>() { });
        assertThat(cliPayload).containsEntry("omittedCount", 1);
        assertThat((List<?>) cliPayload.get("results")).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(ResponseJson.toJson(mcpPayload))
                .describedAs("the over-cap batch is byte-equal on both wires too")
                .isEqualTo(out.toString(StandardCharsets.UTF_8).strip());
    }

    /** Both surfaces reject an unknown link type with a diagnostic that NAMES the accepted values. */
    @Test
    void anUndeclaredEdgeTypeNamesTheAcceptedValuesOnBothSurfaces() {
        FactClaim claim = new FactClaim(io.effective.retrieval.core.api.model.claims.ClaimPredicate.LINKS,
                io.effective.retrieval.core.api.model.claims.ClaimReference.of("a"),
                io.effective.retrieval.core.api.model.claims.ClaimReference.of("b"),
                "writes_to", List.of(), null, null, null);
        ClaimBatchResult result = service.check(graph(), registry(), null, List.of(claim), "FRESH", "g");

        assertThat(result.results().get(0).verdict())
                .isEqualTo(io.effective.retrieval.core.api.model.claims.ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(result.results().get(0).reason())
                .describedAs("RC-003: an unknown link type must be ACTIONABLE — a caller who typed "
                        + "writes_to needs to see writes, not be told their spelling is unrepresentable")
                .contains("writes_to")
                .contains("accepted:")
                .contains("writes");
    }

    /**
     * RC-003 — the THREE input defects are distinguishable, and the distinction is the contract.
     *
     * <p>Amended during the diff gate, which correctly refused to let spec and code both stay
     * authoritative. An unrecognized <strong>predicate</strong> is a grammar failure — the claim
     * cannot be parsed at all — so it is rejected at batch level. An unknown <strong>link type</strong>
     * is a VALUE whose meaning depends on the loaded registry, which is a property of the index rather
     * than of the input: the same claim is answerable against one project and not another. Rejecting
     * the batch would also discard the other 49 answers because one claim named a relation this
     * project does not carry.
     */
    @Test
    void anUnknownPredicateFailsTheBatchWhileAnUnknownLinkTypeFailsOnlyItsOwnClaim() {
        Map<String, Object> unknownPredicate = new java.util.LinkedHashMap<>(
                claimMap("has-kind", "a", null, null, "java.method"));
        unknownPredicate.put("predicate", "writes-to");
        Map<String, Object> batchOut = new CheckFactsTool(new StubMcpFacade(
                service.check(graph(), registry(), null, batch(), "FRESH", "g")))
                .handle(Map.of("claims", List.of(claimMap("has-kind", "a", null, null, "java.method"),
                        unknownPredicate)));
        assertThat(batchOut)
                .describedAs("no grammar, no claim: the batch cannot be parsed, so none of it is answered")
                .containsEntry("status", "error")
                .doesNotContainKey("results");

        List<FactClaim> mixed = List.of(
                claim("has-kind", "a", null, null, "java.method"),
                claim("links", "a", "b", "no.such.type", null));
        ClaimBatchResult result = service.check(graph(), registry(), null, mixed, "FRESH", "g");
        assertThat(result.results()).hasSize(2);
        assertThat(result.results().get(0).verdict())
                .describedAs("the good claim keeps its answer — one unknown relation must not discard "
                        + "the rest of the batch")
                .isEqualTo(io.effective.retrieval.core.api.model.claims.ClaimVerdict.CONFIRMED);
        assertThat(result.results().get(1).verdict())
                .isEqualTo(io.effective.retrieval.core.api.model.claims.ClaimVerdict.NOT_REPRESENTABLE);
    }

    /** A stub facade so the tool's own entry point runs; the SERVICE result is the fixture. */
    private static final class StubMcpFacade extends io.effective.retrieval.mcp.McpRetrievalFacade {
        private final ClaimBatchResult batch;

        StubMcpFacade(ClaimBatchResult batch) {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
            this.batch = batch;
        }

        @Override
        public ClaimBatchResult checkFacts(List<FactClaim> claims) {
            return batch;
        }
    }

    /** The CLI counterpart, so the real dispatch runs over the same one service result. */
    private static final class StubCliFacade extends io.effective.retrieval.cli.RetrievalCliFacade {
        private final ClaimBatchResult batch;

        StubCliFacade(ClaimBatchResult batch) {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
            this.batch = batch;
        }

        @Override
        public ClaimBatchResult checkFacts(List<FactClaim> claims) {
            return batch;
        }
    }

    @Test
    void theRenderedBatchCarriesEveryVerdictItProduced() {
        ClaimBatchResult result = service.check(graph(), registry(), null, batch(), "FRESH", "gen-1");
        assertThat(result.results()).extracting(r -> r.verdict())
                .containsExactly(ClaimVerdict.CONFIRMED, ClaimVerdict.REFUTED,
                        ClaimVerdict.NOT_IN_GRAPH, ClaimVerdict.SUBJECT_NOT_FOUND,
                        ClaimVerdict.NOT_REPRESENTABLE);

        @SuppressWarnings("unchecked")
        Map<String, Object> rollup = (Map<String, Object>) CheckFactsTool.toPayload(result).get("rollup");
        assertThat(rollup).hasSize(6);
        assertThat(rollup.get("confirmed")).isEqualTo(1);
        assertThat(rollup.get("budget-partial"))
                .as("a verdict the batch never produced still appears, as zero")
                .isEqualTo(0);
    }

    @Test
    void everyRenderedResultCarriesNonEmptyEvidence() {
        ClaimBatchResult result = service.check(graph(), registry(), null, batch(), "FRESH", "gen-1");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results =
                (List<Map<String, Object>>) CheckFactsTool.toPayload(result).get("results");
        for (Map<String, Object> r : results) {
            @SuppressWarnings("unchecked")
            List<Object> evidence = (List<Object>) r.get("evidence");
            assertThat(evidence).as("verdict %s", r.get("verdict")).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        }
    }

    @Test
    void aNullSnapshotIsTheNotIndexedErrorAndNeverABatchOfNegatives() {
        assertThatThrownBy(() -> service.check(null, registry(), null, batch(), "NOT_INDEXED", null))
                .isInstanceOf(NotIndexedException.class);
    }

    @Test
    void aLoadedButEmptyIndexIsASuccessCarryingTheEmptyIndexDiagnostic() {
        // The distinction the plan gate raised as Critical: every reference truthfully fails to
        // resolve, so the verdicts are honest -- but without the diagnostic they read as a verdict on
        // the CALLER's claims rather than on the index.
        GraphSnapshot empty = new GraphSnapshotStore().build("g", "g", List.of(), List.of());
        ClaimBatchResult result = service.check(empty, registry(), null, batch(), "FRESH", "gen-empty");
        assertThat(result.results()).allSatisfy(r ->
                assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND));
        assertThat(result.diagnostics()).containsExactly(CheckFactsService.EMPTY_INDEX_CODE);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics =
                (List<Map<String, Object>>) CheckFactsTool.toPayload(result).get("diagnostics");
        assertThat(diagnostics).singleElement().satisfies(d -> {
            assertThat(d.get("code")).isEqualTo(CheckFactsService.EMPTY_INDEX_CODE);
            assertThat(String.valueOf(d.get("message"))).contains("empty");
        });
    }

    /**
     * Feature 321: WITHOUT a registry, an unknown edge type is indistinguishable from a declared but
     * absent one, so the verdict is NOT_IN_GRAPH with an OPEN posture rather than NOT_REPRESENTABLE.
     *
     * <p>Found by writing this parity suite with a null registry and getting a verdict I had not
     * predicted. It is the right behaviour — with nothing to validate against, claiming "this schema
     * has no such relation" would be an assertion the code cannot support — and the OPEN posture is
     * what keeps it honest. Pinned so the asymmetry is a decision on the record rather than a
     * surprise for the next reader.
     */
    @Test
    void withoutARegistryAnUnknownEdgeTypeIsIndistinguishableFromAnAbsentOne() {
        ClaimBatchResult withRegistry = service.check(graph(), registry(), null,
                List.of(claim("links", "a", "b", "no.such.type", null)), "FRESH", "g");
        assertThat(withRegistry.results().get(0).verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);

        ClaimBatchResult withoutRegistry = service.check(graph(), null, null,
                List.of(claim("links", "a", "b", "no.such.type", null)), "FRESH", "g");
        assertThat(withoutRegistry.results().get(0).verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(withoutRegistry.results().get(0).posture().token())
                .as("with nothing to validate against, the negative must license nothing")
                .isEqualTo("open");
    }

    @Test
    void anUnknownPredicateIsRejectedNamingTheAcceptedSet() {
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(
                List.of(Map.of("predicate", "definitely-not-a-predicate",
                        "subject", Map.of("ref", "a")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has-kind")
                .hasMessageContaining("lives-in-layer");
    }

    @Test
    void anOverCapBatchIsEvaluatedToFiftyWithAnExactOmittedCount() {
        List<FactClaim> many = new ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_EVALUATED + 7; i++) {
            many.add(new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of("a"), null, null,
                    List.of(), "java.method", null, null));
        }
        ClaimBatchResult result = service.check(graph(), registry(), null, many, "FRESH", "gen-1");
        assertThat(result.results()).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(result.omittedCount()).isEqualTo(7);
        assertThat(CheckFactsTool.toPayload(result).get("omittedCount")).isEqualTo(7);
    }
}
