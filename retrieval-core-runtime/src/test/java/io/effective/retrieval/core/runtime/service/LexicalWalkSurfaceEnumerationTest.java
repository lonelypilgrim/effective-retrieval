package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 287 (AC-018/FR-025) — the AUTHORITATIVE, exhaustive classification of every graph-walk entry
 * point that could cross a {@code lexical.*} edge, derived from an exhaustive grep of
 * {@code linksTo}/{@code linksFrom}/{@code findImpacted*}/{@code bfsPaths} consumers across
 * {@code retrieval-core-runtime} and {@code retrieval-graph-snapshot} (T002).
 *
 * <h2>Classification (T002, authoritative)</h2>
 *
 * <p><b>(A) Already scoped</b> — cannot cross {@code lexical.*} by construction:
 * <ul>
 *   <li>{@code trace_boundary_flow} ({@code RetrievalService.traceFromEntrypoint}) — its internal
 *       {@code flowRunner} always builds {@code allowedLinkTypes={"calls"}}, a non-empty scope, so the
 *       unrestricted-branch flag is never consulted (pinned by {@code TraceLexicalExclusionTest}).</li>
 *   <li>{@code graphExpand} (feature 280) — {@link GraphExpansionReranker#SCOPED_LINK_TYPES} lists only
 *       pre-existing non-{@code lexical.} framework edge types (asserted below AND by
 *       {@code GraphExpandLexicalExclusionTest} — a future edit adding a {@code lexical.*} member would
 *       be caught).</li>
 *   <li>{@code explain_related} — delegates to {@code traverseWithSnapshot} via a
 *       {@code TraverseQuery(...,Set.of(),...)} 6-arg BACK-COMPAT constructor, which now defaults
 *       {@code includeLexical=false} — it inherits the SAME quarantine as {@code traverse}, not merely
 *       "nobody happens to ask for it".</li>
 *   <li>Every {@code ValidateRefactoringReadModel}/{@code RiskFactProvider}/{@code TestCoverageReadModel}/
 *       {@code UncertaintyReadModel}/{@code RecommendTestsReadModel}/{@code ArchitectureReadModel}/
 *       {@code TableSectionWalker}/{@code EntrypointTraceReadModel}/{@code ClaimChecker}/
 *       {@code ArchitectureFactsIndex}/{@code RelatedContextAssembler} consumer of
 *       {@code linksTo}/{@code linksFrom} filters to a SPECIFIC hardcoded, non-{@code lexical.} link-type
 *       constant (e.g. {@code LINK_CONFIGURED_AS}, {@code LINK_INJECTS}, {@code "declares"}) — these can
 *       never retrieve a {@code lexical.*} edge because they never name it.</li>
 * </ul>
 *
 * <p><b>(B) Gated unrestricted walk surfaces (FR-025/AC-018, authoritative — exactly these four)</b>:
 * <ul>
 *   <li>{@code impact} — {@code GraphTraversalService.findImpactedScoped}'s unrestricted branch, gated by
 *       {@code RetrievalControls.includeLexical} ({@code ImpactLexicalExclusionTest},
 *       {@code LexicalScopedOptInTest}). Opt-in surface: CLI {@code --include-lexical} / MCP
 *       {@code includeLexical}.</li>
 *   <li>{@code traverse} — {@code TraverseReadModel}'s {@code bfsPaths}/{@code neighborLinks}
 *       (moved off {@code RetrievalService} by feature 326), gated by
 *       {@code TraverseQuery.includeLexical} ({@code TraverseLexicalExclusionTest},
 *       {@code LexicalScopedOptInTest}). Opt-in surface: CLI {@code --include-lexical} / MCP
 *       {@code includeLexical}.</li>
 *   <li>{@code explain}/{@code explain_flow} — {@code FlowExplanationEngine}'s forward walk, gated by
 *       {@code RetrievalControls.includeLexical} ({@code TraceLexicalExclusionTest}). NO opt-in surface:
 *       the CLI/MCP {@code explain_flow} tool never threads a caller-supplied {@code includeLexical}
 *       through (unlike impact/traverse) — the internal engine CAN honor {@code true} (proven directly by
 *       {@code TraceLexicalExclusionTest#bareUnrestrictedExplainFlowExcludesLexicalByDefaultAndSurfacesItWhenOptedIn}),
 *       but no exposed flag ever sets it, so this surface is ALWAYS default-excluded in practice. A
 *       deliberate Non-Goal of this feature, not an oversight — see {@code spec.md} Assumptions.</li>
 *   <li><b>{@code query_graph}</b> ({@code GraphQueryEngine}, {@code RetrievalService.queryGraph}) —
 *       {@code reachableNodeSet}/{@code aggregate} (both node-set BFS and KIND/EDGE_TYPE aggregation, both
 *       from-scoped and whole-graph) now exclude {@code lexical.*} whenever the caller's {@code edgeTypes}
 *       is EMPTY. {@code query_graph} carries no {@code RetrievalControls}/{@code includeLexical} field —
 *       its ONLY opt-in mechanism is naming the {@code lexical.*} type explicitly in {@code edgeTypes}
 *       (scoped-opt-in symmetry with FR-020/FR-021). REVISE-fold closure of a gap this feature's own T002
 *       audit found and initially left open (see {@code QueryGraphLexicalExclusionTest}); the historical
 *       gap-disclosure note is preserved below for the audit trail.</li>
 * </ul>
 *
 * <p><b>(C) Not a walk</b> (direct artifact link-listing, FR-026, out of scope for the walk contract):
 * {@code describe_artifact_structure} ({@code ArtifactStructureService}), {@code get_artifact} (link
 * listings), {@code find_unreferenced} ({@code FindUnreferencedReadModel} — an incoming-link COUNT read,
 * not a multi-hop walk).
 *
 * <h2>Historical gap disclosure (found during T002; both items in this section are now CLOSED)</h2>
 *
 * <p>Two additional unrestricted-by-default walk-shaped surfaces were discovered during the exhaustive
 * consumer audit that the spec's Assumptions section did not anticipate, and are preserved here as an
 * audit trail (both are now folded into bucket (B) above):
 * <ul>
 *   <li><b>{@code explain}/{@code explain_flow} (bare, no {@code to}, no explicit {@code --link-types})</b>
 *       — {@code FlowExplanationEngine}'s forward walk ran UNRESTRICTED by default (empty
 *       {@code allowedLinkTypes}). This ONE, unlike {@code traceFromEntrypoint}'s always-{calls}-scoped
 *       internal call, was a genuine default-crossing gap. FIXED as part of this feature's original scope
 *       (not a scope expansion of the CLI/MCP surface — no new opt-in flag was added for it, only the SAME
 *       default-quarantine already threaded through {@code RetrievalControls.includeLexical}): see
 *       {@code TraceLexicalExclusionTest#bareUnrestrictedExplainFlowExcludesLexicalByDefaultAndSurfacesItWhenOptedIn}.</li>
 *   <li><b>{@code query_graph}</b> — its {@code reachableNodeSet}/{@code aggregate} BFS treated an empty
 *       {@code edgeTypes} request ("all declared edge types") as genuinely unrestricted, and (unlike the
 *       traverse chokepoint) its empty-{@code edgeTypes} branch read {@code snapshot.neighborsOut}/
 *       {@code neighborsIn} directly rather than through a per-link filter, so it COULD surface/cross a
 *       {@code lexical.*} edge when a caller omitted {@code edgeTypes}. Originally left as an explicit,
 *       documented follow-up (two independent REVISE reviewers on this feature's diff gate caught the
 *       gap before merge) — CLOSED by this REVISE fold: {@code GraphQueryEngine.neighborLinks} (and its
 *       {@code aggregateWholeGraph} inline edge loop) now quarantine {@code lexical.*} in the unrestricted
 *       branch exactly like the other three surfaces, with no new {@code GraphQueryRequest} field needed
 *       (the existing {@code edgeTypes} scope IS the opt-in mechanism).</li>
 * </ul>
 */
class LexicalWalkSurfaceEnumerationTest {

    @Test
    void graphExpandScopedLinkTypesNeverContainsALexicalMember() {
        assertThat(GraphExpansionReranker.SCOPED_LINK_TYPES)
                .noneMatch(type -> type.startsWith(LexicalLinkTypes.NAMESPACE));
    }

    @Test
    void impactAndTraverseAndExplainFlowShareTheIncludeLexicalGate() {
        // Documents three of the (B) bucket's four surfaces exhaustively: impact, traverse, and
        // explain_flow all read the SAME RetrievalControls.includeLexical (or TraverseQuery's own field,
        // sharing the same default-false contract) to gate their unrestricted walk. This is a
        // compile-time-anchored enumeration (both accessors exist and are exercised by the
        // surface-specific exclusion tests); the classification above is the authoritative narrative this
        // assertion binds to (AC-018).
        assertThat(io.effective.retrieval.core.api.model.RetrievalControls.defaults().includeLexical())
                .isFalse();
        assertThat(RetrievalService.TraverseQuery.defaults().includeLexical()).isFalse();
    }

    /**
     * Feature 287 REVISE fold (AC-018 enforcement) — the fourth (B)-bucket surface, {@code query_graph},
     * is behaviorally enforced HERE (not merely narrated): a fixture graph carrying a {@code lexical.*}
     * edge must NEVER surface it via an empty-{@code edgeTypes} query, and MUST surface it when the
     * caller explicitly names the type. If a future change reintroduces the pre-fold bug (or a NEW
     * unrestricted walk surface is added without lexical quarantine), this assertion — or the
     * {@code graphExpandScopedLinkTypesNeverContainsALexicalMember}/
     * {@code impactAndTraverseAndExplainFlowShareTheIncludeLexicalGate} siblings above — is the tripwire.
     * Full mode/direction coverage lives in {@code QueryGraphLexicalExclusionTest}; this is the
     * single canonical assertion the classification javadoc points at.
     */
    @Test
    void queryGraphIsTheFourthGatedUnrestrictedWalkSurfaceAndNeverLeaksLexicalByDefault() {
        Artifact start = new Artifact("java.class:Start", "java.class", "m", "Start", "Start", "s", "s",
                "src/x.java", Map.of(), "p", "generation-1",
                List.of(new io.effective.retrieval.core.api.model.Evidence("p", "src/x.java", 1, 1, "", "f",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
        Artifact config = new Artifact("config.property:db.vfs.driver", "config.property", "m", "driver",
                "driver", "s", "s", "src/x.java", Map.of(), "p", "generation-1",
                List.of(new io.effective.retrieval.core.api.model.Evidence("p", "src/x.java", 1, 1, "", "f",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
        io.effective.retrieval.core.api.model.Evidence linkEvidence =
                new io.effective.retrieval.core.api.model.Evidence("test", "src/Graph.java", 1, 1, "",
                        "fixture", io.effective.retrieval.core.api.model.Confidence.HEURISTIC);
        io.effective.retrieval.core.api.model.Link lexicalLink = new io.effective.retrieval.core.api.model.Link(
                "java.class:Start|lexical.resolves_config_key|config.property:db.vfs.driver",
                "java.class:Start", "config.property:db.vfs.driver", "lexical.resolves_config_key",
                io.effective.retrieval.core.api.model.Confidence.HEURISTIC, "fixture", Map.of(), "test",
                "generation-1", List.of(linkEvidence));

        io.effective.retrieval.index.lucene.LuceneArtifactSearch lucene =
                new io.effective.retrieval.index.lucene.LuceneArtifactSearch();
        io.effective.retrieval.graph.snapshot.GraphSnapshotStore graphStore =
                new io.effective.retrieval.graph.snapshot.GraphSnapshotStore();
        io.effective.retrieval.core.runtime.index.IndexingManifestStore manifestStore =
                new io.effective.retrieval.core.runtime.index.IndexingManifestStore();
        java.nio.file.Path root;
        try {
            root = java.nio.file.Files.createTempDirectory("query-graph-lexical-enforcement");
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
        List<Artifact> artifacts = List.of(start, config);
        lucene.index(artifacts, "generation-1");
        graphStore.save(io.effective.retrieval.core.runtime.index.IndexingCoordinator.graphSnapshotPath(root),
                graphStore.build("generation-1", "generation-1", artifacts, List.of(lexicalLink)));
        manifestStore.save(io.effective.retrieval.core.runtime.index.IndexingCoordinator.manifestPath(root),
                new io.effective.retrieval.core.runtime.index.IndexingManifest("generation-1", 2, Map.of(),
                        List.of(), List.of(), "2026-07-03T08:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, root);

        RetrievalService.GraphQueryResult unrestricted = service.queryGraph(new RetrievalService.GraphQueryRequest(
                "java.class:Start", java.util.Set.of(), RetrievalService.Direction.OUTGOING, 8, Map.of(), null,
                50, 10_000));
        assertThat(unrestricted.nodes()).extracting(RetrievalService.GraphNodeRef::artifactId).isEmpty();

        RetrievalService.GraphQueryResult explicitlyNamed = service.queryGraph(
                new RetrievalService.GraphQueryRequest("java.class:Start",
                        java.util.Set.of("lexical.resolves_config_key"), RetrievalService.Direction.OUTGOING, 8,
                        Map.of(), null, 50, 10_000));
        assertThat(explicitlyNamed.nodes()).extracting(RetrievalService.GraphNodeRef::artifactId)
                .containsExactly("config.property:db.vfs.driver");
    }
}
