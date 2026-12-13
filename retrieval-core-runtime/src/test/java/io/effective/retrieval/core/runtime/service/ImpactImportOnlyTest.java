package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T025, FR-013a, research R3/R6) through the real {@code RetrievalService.impact}. Core never names
 * the link type: it reads the reserved {@code defaultWalk} and {@code sites} fields, so the links here carry the
 * exact field shape the java-source extractor emits (its own tests pin that shape on real source).
 *
 * <p>The graph: {@code T} declares {@code a()}. {@code U#t} is a field of type {@code T}; {@code V} only imports
 * {@code T} without using it; {@code C#use()} calls {@code a()}; {@code C} declares {@code use()}; {@code Y#c} is a
 * field of type {@code C}. {@code Lone} declares nothing and {@code Z#lone} is a field of that type. The graph is
 * {@link ImportOnlyWalkFixture}'s plus {@code Y} and {@code Z}.
 */
class ImpactImportOnlyTest {
    private static final String T = ImportOnlyWalkFixture.T;
    private static final String A = ImportOnlyWalkFixture.A;
    private static final String U = ImportOnlyWalkFixture.U;
    private static final String V = ImportOnlyWalkFixture.V;
    private static final String C = ImportOnlyWalkFixture.C;
    private static final String USE = ImportOnlyWalkFixture.USE;
    private static final String LONE = ImportOnlyWalkFixture.LONE;
    private static final String Y = "java.field:q.Y#c";
    private static final String Z = "java.field:q.Z#lone";

    @TempDir
    Path projectRoot;

    @Test
    void theDefaultWalkSkipsAnImportOnlyDependentAndCallsRowsCarryNoSites() {
        ImpactResult result = indexed().impact(query(T, 1, controls -> controls));

        assertThat(rows(result)).containsExactly(
                tuple(U, 1, "references_type", null, List.of("field")),
                tuple(USE, 1, "calls", A, null));
    }

    @Test
    void includeImportOnlyAdmitsIt() {
        ImpactResult result = indexed().impact(query(T, 1, controls -> controls.withIncludeImportOnly(true)));

        assertThat(rows(result)).containsExactly(
                tuple(V, 1, "references_type", null, List.of("import-unused")),
                tuple(U, 1, "references_type", null, List.of("field")),
                tuple(USE, 1, "calls", A, null));
    }

    @Test
    void anExplicitReferencesTypeScopeAdmitsItWithoutTheWiden() {
        ImpactResult result = indexed().impact(query(T, 1, Set.of("references_type"), controls -> controls));

        assertThat(rows(result)).containsExactly(
                tuple(V, 1, "references_type", null, List.of("import-unused")),
                tuple(U, 1, "references_type", null, List.of("field")));
    }

    @Test
    void aRolledUpRowKeepsItsLinkSitesBesideViaMember() {
        ImpactResult result = indexed().impact(query(T, 3, controls -> controls));

        assertThat(rows(result)).containsExactly(
                tuple(U, 1, "references_type", null, List.of("field")),
                tuple(USE, 1, "calls", A, null),
                tuple(C, 2, "declares", A, null),
                tuple(Y, 3, "references_type", A, List.of("field")));
    }

    @Test
    void aMemberlessOriginTakesTheSingleOriginPathWithLinkSites() {
        ImpactResult result = indexed().impact(query(LONE, 8, controls -> controls));

        assertThat(rows(result)).containsExactly(tuple(Z, 1, "references_type", null, List.of("parameter", "return")));
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void theEstimateChargesLinkSitesOnlyWhereARowHasThem() {
        ImpactHop plain = new ImpactHop(U, "java.field", "t", 1, "references_type", null, Confidence.EXACT);
        ImpactHop sited = new ImpactHop(U, "java.field", "t", 1, "references_type", null, Confidence.EXACT, null,
                List.of("field", "return"));

        // ,"linkSites":[] is 14 characters, and each site adds its quotes and comma.
        assertThat(io.effective.retrieval.core.runtime.shaping.ResponseEstimator.impactBytes(List.of(sited))
                - io.effective.retrieval.core.runtime.shaping.ResponseEstimator.impactBytes(List.of(plain)))
                .isEqualTo(14 + "field".length() + 3 + "return".length() + 3);
    }

    private static List<org.assertj.core.groups.Tuple> rows(ImpactResult result) {
        return result.impacted().stream().map(hop -> tuple(hop.artifactId(), hop.hopDistance(), hop.linkType(),
                hop.viaMember(), hop.linkSites())).toList();
    }

    /** The shared walk fixture plus {@code Y#c} (a field of type {@code C}) and {@code Z#lone} (of type Lone). */
    private RetrievalService indexed() {
        return ImportOnlyWalkFixture.service(projectRoot,
                List.of(ImportOnlyWalkFixture.artifact(Y, "java.field", "c"),
                        ImportOnlyWalkFixture.artifact(Z, "java.field", "lone")),
                List.of(ImportOnlyWalkFixture.link(Y, C, "references_type",
                                ImportOnlyWalkFixture.referenceFields(List.of("field"))),
                        ImportOnlyWalkFixture.link(Z, LONE, "references_type",
                                ImportOnlyWalkFixture.referenceFields(List.of("parameter", "return"), 2))));
    }

    private static ImpactQuery query(String origin, int depth,
            java.util.function.UnaryOperator<RetrievalControls> adjust) {
        return query(origin, depth, Set.of(), adjust);
    }

    private static ImpactQuery query(String origin, int depth, Set<String> linkTypes,
            java.util.function.UnaryOperator<RetrievalControls> adjust) {
        RetrievalControls d = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(d.minScore(), 50, d.maxResponseSize(), d.maxHops(), depth,
                d.bm25MaxCandidates(), d.includeLowConfidence(), linkTypes, Set.of(), DetailLevel.STANDARD);
        return new ImpactQuery(origin, adjust.apply(controls), null);
    }
}
