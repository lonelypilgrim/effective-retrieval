package io.effective.retrieval.core.runtime.structure;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Composes the {@code describe_artifact_structure} envelope on demand from an
 * already-loaded {@link GraphSnapshot} (Feature 058). Owns provider dispatch
 * (via {@link StructureProviderRegistry}), the generic fallback, bounded
 * relationships, limit/size enforcement, deterministic follow-up handles,
 * request-scoped diagnostics, and {@code responseConfidence}.
 *
 * <p>The subject artifact resolves via {@link GraphSnapshot#artifact(String)}
 * and neighbors via the bounded {@link GraphSnapshot#linksFrom(String)} /
 * {@link GraphSnapshot#linksTo(String)}; this service MUST NOT call
 * {@link GraphSnapshot#linksUnboundedScan()} (FR-004). Freshness detection and
 * snapshot loading are the caller's responsibility ({@code RetrievalService});
 * this method takes the loaded snapshot so it is unit-testable in isolation.
 */
public final class ArtifactStructureService {

    static final String PRODUCER = "core-runtime";
    static final String DIAG_NOT_FOUND = "artifact_structure.not_found";
    static final String DIAG_GENERIC_FALLBACK = "artifact_structure.generic_fallback";
    static final String DIAG_PROVIDER_ERROR = "artifact_structure.provider_error";
    static final String DIAG_TRUNCATED = "artifact_structure.truncated";

    static final String FOLLOWUP_CONTINUE_SECTION = "CONTINUE_SECTION";
    static final String FOLLOWUP_EXPAND_RELATIONSHIPS = "EXPAND_RELATIONSHIPS";

    private final StructureProviderRegistry registry;
    private final GenericStructureFallback fallback;
    // Feature 166 — composes the negativeConstraints block on the RESOLVED-subject path only (FR-017). Pure
    // projection over the same bounded snapshot reads; never calls linksUnboundedScan().
    private final io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel negativeReadModel =
            new io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel();
    // Feature 167 — the shared uncertainty composer for the describe full-block attachment (US3).
    private final io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel uncertaintyReadModel =
            new io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel();
    // Same default Jackson configuration as the MCP transport encoder
    // (McpServerMain.JSON = new ObjectMapper()); core-runtime cannot depend on
    // retrieval-mcp, so an equivalently-configured mapper measures the budget.
    private final ObjectMapper json;

    public ArtifactStructureService(StructureProviderRegistry registry) {
        this.registry = registry;
        this.fallback = new GenericStructureFallback();
        this.json = new ObjectMapper();
    }

    /**
     * Back-compat 3-arg entry preserved for callers (058 contract). Delegates to
     * the 4-arg overload with a null cluster service — no FETCH_CLUSTER
     * follow-up is ever emitted on this path, identical observable behavior to
     * pre-059.
     */
    public ArtifactStructure describe(GraphSnapshot snapshot, StructureRequest request,
                                      List<Diagnostic> freshnessDiagnostics) {
        return describe(snapshot, request, freshnessDiagnostics, null);
    }

    /**
     * Feature 166 — back-compat overload defaulting the negative-constraints config to {@link
     * io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig#DEFAULT} with no config warnings.
     */
    public ArtifactStructure describe(GraphSnapshot snapshot, StructureRequest request,
                                      List<Diagnostic> freshnessDiagnostics,
                                      io.effective.retrieval.cluster.api.ClusterSnapshotService clusterServiceOrNull) {
        return describe(snapshot, request, freshnessDiagnostics, clusterServiceOrNull,
                io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig.DEFAULT, null);
    }

    /**
     * Feature 059 (research R6, revised): per-call seam for the FETCH_CLUSTER
     * follow-up. When {@code clusterServiceOrNull != null} AND the resolved
     * subject artifact is clustered in the loaded cluster snapshot, the
     * envelope's {@code followupHandles} gains one additional entry of kind
     * {@code "FETCH_CLUSTER"} with params {@code {artifactId: <subjectId>}},
     * re-issuable against {@code cluster_for_artifact}. When the cluster
     * service is null or the artifact is unclustered, no new follow-up is
     * emitted — back-compat with all 058 call sites.
     */
    public ArtifactStructure describe(GraphSnapshot snapshot, StructureRequest request,
                                      List<Diagnostic> freshnessDiagnostics,
                                      io.effective.retrieval.cluster.api.ClusterSnapshotService clusterServiceOrNull,
                                      io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig
                                              negativeConfig,
                                      List<String> negativeWarnings) {
        String generation = generation(snapshot);
        List<Diagnostic> diagnostics = new ArrayList<>(
                freshnessDiagnostics == null ? List.of() : freshnessDiagnostics);

        String id = request.artifactId();
        Optional<Artifact> resolved = (id == null || id.isBlank()) ? Optional.empty() : snapshot.artifact(id);
        if (resolved.isEmpty()) {
            diagnostics.add(diagnostic(DIAG_NOT_FOUND, DiagnosticSeverity.WARN,
                    "No artifact with id: " + label(id), generation,
                    id == null ? List.of() : List.of(id), Map.of()));
            return new ArtifactStructure(generation, null, List.of(), List.of(), List.of(),
                    diagnostics, List.of(), List.of(), Confidence.INFERRED);
        }

        Artifact artifact = resolved.get();
        ArtifactIdentity identity = ArtifactIdentity.of(artifact);

        Sections sectionResult = composeSections(artifact, request, diagnostics, generation);
        boolean usedFallback = sectionResult.usedFallback();

        List<StructureTruncation> truncations = new ArrayList<>();
        List<StructureFollowup> followups = new ArrayList<>();
        List<StructureSection> sections = enforceSectionLimits(sectionResult.sections(), request, id,
                truncations, followups);

        List<StructureRelationship> relationships = new ArrayList<>();
        // Feature 230 (C1): the FULL pre-cap relationship set (both directions, BEFORE the per-direction
        // subList truncation), tallied inside collectDirection. composeRelationships returns the ALREADY
        // truncated list, so the summary MUST be built from this full collector and attached LATE.
        List<StructureRelationship> fullRelationships = new ArrayList<>();
        if (request.includeRelationships()) {
            relationships = composeRelationships(snapshot, id, request, truncations, followups,
                    fullRelationships);
        }

        // Feature 059: when the subject is clustered, emit a FETCH_CLUSTER follow-up.
        // Cluster service is nullable; emission is O(1) (membershipFor).
        if (clusterServiceOrNull != null
                && clusterServiceOrNull.membershipFor(artifact.id()).isPresent()) {
            followups.add(new StructureFollowup("FETCH_CLUSTER",
                    Map.of("artifactId", artifact.id())));
        } else if (clusterServiceOrNull == null && diagnostics.stream()
                .noneMatch(diagnostic -> ClusteringDiagnosticCodes.LOAD_ERROR.equals(diagnostic.code()))) {
            // Feature 203 (D3) — honest-empty: clustering is disabled / the snapshot is absent, so no
            // cluster context exists for this artifact. INFO (clusters are a secondary section of a
            // structure describe). Added to the diagnostics list that reaches the ArtifactStructure
            // constructor BEFORE enforceResponseSize. The artifact-not-found early return is excluded.
            diagnostics.add(new Diagnostic(ClusteringDiagnosticCodes.NOT_INDEXED, DiagnosticSeverity.INFO,
                    "Clustering is not enabled; no cluster context is available for this artifact.",
                    List.of(artifact.id()), null, List.of(),
                    ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION, generation,
                    ClusteringDiagnosticCodes.PRODUCER));
        }

        ArtifactStructure resolvedStructure = enforceResponseSize(generation, identity, artifact.evidence(),
                sections, relationships, diagnostics, truncations, followups, usedFallback, request);
        // Feature 166 (FR-001/FR-017): attach the negativeConstraints block on the resolved subject only.
        ArtifactStructure withNegative = resolvedStructure.withNegativeConstraints(
                negativeConstraints(snapshot, artifact, negativeConfig, negativeWarnings));
        // Feature 167 (US3/FR-008): attach the SHARED full uncertainty block (as a core-api view) on the
        // resolved subject only. Bounded reads only; mirrors the negativeConstraints attachment.
        // I-3 (167 remediation): GUARANTEE co-residency — pass the surface's remaining byte headroom (ceiling −
        // the post-negative envelope size) so the block trims to min(BLOCK_BYTE_BUDGET, headroom) and the served
        // response stays ≤ the surface ceiling even when the describe envelope is already near-budget.
        int byteHeadroom = request.maxResponseSize() - serializedSize(withNegative);
        io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock uncertaintyBlock =
                uncertaintyReadModel.compose(snapshot, artifact, byteHeadroom);
        ArtifactStructure withUncertainty =
                withNegative.withUncertainty(UncertaintyViewMapper.toView(uncertaintyBlock));
        // Feature 230 (C1 / I4 / FR-008/FR-019): build the relationshipSummary from the FULL pre-cap collector
        // (both directions, BEFORE the subList + byte-ceiling trims) and ATTACH it LATE so it reflects the full
        // set yet survives the trim rebuilds. Absent (null) when the relationship set is empty.
        return withUncertainty.withRelationshipSummary(RelationshipSummaryBuilder.build(fullRelationships));
    }

    /**
     * Compose + project the negativeConstraints block (core-runtime block → core-api view) for the subject.
     * Threads the query-time-loaded {@link io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig}
     * (disabledRules / downgradeToAdvisory / generatedPathGlobs) AND its CLOSED {@code negative.config.*} warnings
     * exactly as {@code FixContextService} does, so config takes effect on the describe surface (C-1).
     */
    private NegativeConstraintsView negativeConstraints(GraphSnapshot snapshot, Artifact artifact,
            io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig negativeConfig,
            List<String> negativeWarnings) {
        io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig effective = negativeConfig == null
                ? io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig.DEFAULT : negativeConfig;
        io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock block =
                negativeReadModel.compose(snapshot, artifact, effective, negativeWarnings, null);
        return NegativeConstraintsViewMapper.toView(block);
    }

    // ----- sections: provider dispatch or generic fallback -----

    private Sections composeSections(Artifact artifact, StructureRequest request,
                                     List<Diagnostic> diagnostics, String generation) {
        List<StructureProvider> providers = registry.providersFor(artifact.kind());
        if (providers.isEmpty()) {
            diagnostics.add(diagnostic(DIAG_GENERIC_FALLBACK, DiagnosticSeverity.INFO,
                    "No structure provider for kind '" + artifact.kind() + "'; used generic fallback.",
                    generation, List.of(artifact.id()), Map.of("kind", artifact.kind())));
            return new Sections(fallback.sections(artifact), true);
        }
        List<StructureSection> composed = new ArrayList<>();
        boolean providerError = false;
        StructureContext ctx = new StructureContext(artifact, request.maxItemsPerSection());
        for (StructureProvider provider : providers) {
            try {
                List<StructureSection> produced = provider.sections(artifact, ctx);
                if (produced != null) {
                    composed.addAll(produced);
                }
            } catch (RuntimeException ex) {
                providerError = true;
                diagnostics.add(diagnostic(DIAG_PROVIDER_ERROR, DiagnosticSeverity.WARN,
                        "Structure provider '" + provider.pluginId() + "' failed for kind '"
                                + artifact.kind() + "': " + ex.getClass().getSimpleName(),
                        generation, List.of(artifact.id()),
                        Map.of("pluginId", provider.pluginId(), "kind", artifact.kind())));
            }
        }
        if (providerError) {
            // Recovery (research R1): use the generic fallback for the whole artifact.
            return new Sections(fallback.sections(artifact), true);
        }
        return new Sections(composed, false);
    }

    // ----- section limits: maxSections + maxItemsPerSection -----

    private List<StructureSection> enforceSectionLimits(List<StructureSection> raw, StructureRequest request,
                                                        String id, List<StructureTruncation> truncations,
                                                        List<StructureFollowup> followups) {
        int maxSections = request.maxSections();
        List<StructureSection> kept = raw.size() > maxSections ? raw.subList(0, maxSections) : raw;
        if (raw.size() > maxSections) {
            truncations.add(new StructureTruncation("sections", maxSections, maxSections,
                    raw.size() - maxSections, null));
        }
        int maxItems = request.maxItemsPerSection();
        List<StructureSection> bounded = new ArrayList<>(kept.size());
        for (StructureSection section : kept) {
            List<StructureSectionItem> items = section.items();
            if (items.size() <= maxItems) {
                bounded.add(section);
                continue;
            }
            StructureFollowup followup = new StructureFollowup(FOLLOWUP_CONTINUE_SECTION, orderedMap(
                    "artifactId", id, "section", section.name(), "offset", maxItems,
                    "maxItemsPerSection", items.size()));
            StructureTruncation truncation = new StructureTruncation("section:" + section.name(), maxItems,
                    maxItems, items.size() - maxItems, followup);
            truncations.add(truncation);
            followups.add(followup);
            bounded.add(new StructureSection(section.name(), section.title(),
                    new ArrayList<>(items.subList(0, maxItems)), truncation));
        }
        return bounded;
    }

    // ----- relationships: bounded inbound/outbound, grouped + ordered -----

    private List<StructureRelationship> composeRelationships(GraphSnapshot snapshot, String id,
                                                             StructureRequest request,
                                                             List<StructureTruncation> truncations,
                                                             List<StructureFollowup> followups,
                                                             List<StructureRelationship> fullCollector) {
        List<StructureRelationship> all = new ArrayList<>();
        all.addAll(collectDirection(snapshot, snapshot.linksFrom(id), Direction.OUTGOING,
                request.maxOutgoingLinks(), id, "maxOutgoingLinks", truncations, followups, fullCollector));
        all.addAll(collectDirection(snapshot, snapshot.linksTo(id), Direction.INCOMING,
                request.maxIncomingLinks(), id, "maxIncomingLinks", truncations, followups, fullCollector));
        return all;
    }

    private List<StructureRelationship> collectDirection(GraphSnapshot snapshot, Iterable<Link> linkIterable,
                                                         Direction direction, int limit, String id,
                                                         String limitParam, List<StructureTruncation> truncations,
                                                         List<StructureFollowup> followups,
                                                         List<StructureRelationship> fullCollector) {
        List<Link> links = new ArrayList<>();
        for (Link link : linkIterable) {
            links.add(link);
        }
        links.sort(Comparator.comparing(Link::type)
                .thenComparing(link -> neighborId(link, direction)));
        int total = links.size();
        // Feature 230 (C1): record EVERY link of this direction into the full collector BEFORE the subList cap
        // (only the type matters for the byKind tally, but a faithful StructureRelationship is recorded so the
        // builder operates on the same shape the served list uses).
        for (Link link : links) {
            String neighborId = neighborId(link, direction);
            Optional<Artifact> neighbor = snapshot.artifact(neighborId);
            fullCollector.add(new StructureRelationship(direction, link.type(), neighborId,
                    neighbor.map(Artifact::kind).orElse(null), neighbor.map(Artifact::name).orElse(null),
                    link.confidence(), link.reason(),
                    link.evidence().isEmpty() ? null : link.evidence().get(0)));
        }
        List<Link> kept = total > limit ? links.subList(0, limit) : links;
        List<StructureRelationship> relationships = new ArrayList<>(kept.size());
        for (Link link : kept) {
            String neighborId = neighborId(link, direction);
            Optional<Artifact> neighbor = snapshot.artifact(neighborId);
            String neighborKind = neighbor.map(Artifact::kind).orElse(null);
            String neighborName = neighbor.map(Artifact::name).orElse(null);
            Evidence evidence = link.evidence().isEmpty() ? null : link.evidence().get(0);
            relationships.add(new StructureRelationship(direction, link.type(), neighborId,
                    neighborKind, neighborName, link.confidence(), link.reason(), evidence));
        }
        if (total > limit) {
            StructureFollowup followup = new StructureFollowup(FOLLOWUP_EXPAND_RELATIONSHIPS, orderedMap(
                    "artifactId", id, "direction", direction.name(), "offset", limit, limitParam, total));
            truncations.add(new StructureTruncation("relationships:" + direction.name(), limit, limit,
                    total - limit, followup));
            followups.add(followup);
        }
        return relationships;
    }

    private static String neighborId(Link link, Direction direction) {
        return direction == Direction.OUTGOING ? link.targetId() : link.sourceId();
    }

    // ----- serialized-size budget (research R5) -----

    private ArtifactStructure enforceResponseSize(String generation, ArtifactIdentity identity,
                                                  List<Evidence> primaryEvidence,
                                                  List<StructureSection> sections,
                                                  List<StructureRelationship> relationships,
                                                  List<Diagnostic> baseDiagnostics,
                                                  List<StructureTruncation> structuralTruncations,
                                                  List<StructureFollowup> followups, boolean usedFallback,
                                                  StructureRequest request) {
        List<StructureSection> workingSections = new ArrayList<>(sections);
        List<StructureRelationship> workingRelationships = new ArrayList<>(relationships);
        int responseOmitted = 0;
        ArtifactStructure candidate = assemble(generation, identity, primaryEvidence, workingSections,
                workingRelationships, baseDiagnostics, structuralTruncations, followups, usedFallback,
                request, responseOmitted);
        while (serializedSize(candidate) > request.maxResponseSize()) {
            boolean trimmed;
            if (!workingRelationships.isEmpty()) {
                workingRelationships.remove(workingRelationships.size() - 1);
                trimmed = true;
            } else {
                trimmed = removeTrailingSectionItem(workingSections);
            }
            responseOmitted++;
            candidate = assemble(generation, identity, primaryEvidence, workingSections, workingRelationships,
                    baseDiagnostics, structuralTruncations, followups, usedFallback, request, responseOmitted);
            if (!trimmed) {
                // Only identity (and diagnostics) remain — always retained even if it alone
                // exceeds the budget (research R5). Record the response truncation and stop.
                break;
            }
        }
        return candidate;
    }

    private ArtifactStructure assemble(String generation, ArtifactIdentity identity,
                                       List<Evidence> primaryEvidence,
                                       List<StructureSection> sections,
                                       List<StructureRelationship> relationships,
                                       List<Diagnostic> baseDiagnostics,
                                       List<StructureTruncation> structuralTruncations,
                                       List<StructureFollowup> followups, boolean usedFallback,
                                       StructureRequest request, int responseOmitted) {
        List<StructureTruncation> truncations = new ArrayList<>(structuralTruncations);
        if (responseOmitted > 0) {
            truncations.add(new StructureTruncation("response", request.maxResponseSize(), 0,
                    responseOmitted, null));
        }
        List<Evidence> evidence = new ArrayList<>(primaryEvidence);
        for (StructureRelationship relationship : relationships) {
            if (relationship.evidence() != null) {
                evidence.add(relationship.evidence());
            }
        }
        List<Diagnostic> diagnostics = new ArrayList<>(baseDiagnostics);
        if (!truncations.isEmpty()) {
            diagnostics.add(diagnostic(DIAG_TRUNCATED, DiagnosticSeverity.INFO,
                    "Response truncated; see truncation entries and follow-up handles.", generation,
                    List.of(request.artifactId()), Map.of("scopes",
                            truncations.stream().map(StructureTruncation::scope).toList())));
        }
        Confidence confidence = (!usedFallback && truncations.isEmpty()) ? Confidence.EXACT : Confidence.INFERRED;
        return new ArtifactStructure(generation, identity, sections, relationships, evidence, diagnostics,
                truncations, followups, confidence);
    }

    private boolean removeTrailingSectionItem(List<StructureSection> sections) {
        for (int i = sections.size() - 1; i >= 0; i--) {
            StructureSection section = sections.get(i);
            if (section.items().isEmpty()) {
                continue;
            }
            List<StructureSectionItem> trimmed = new ArrayList<>(section.items());
            trimmed.remove(trimmed.size() - 1);
            if (trimmed.isEmpty()) {
                sections.remove(i);
            } else {
                sections.set(i, new StructureSection(section.name(), section.title(), trimmed, section.truncation()));
            }
            return true;
        }
        return false;
    }

    private int serializedSize(ArtifactStructure structure) {
        try {
            return json.writeValueAsBytes(structure).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0;
        }
    }

    // ----- helpers -----

    private static String generation(GraphSnapshot snapshot) {
        String generation = snapshot.graphGenerationId();
        return generation == null || generation.isBlank() ? "unknown" : generation;
    }

    private static String label(String id) {
        if (id == null) {
            return "<null>";
        }
        return id.isBlank() ? "<blank>" : id;
    }

    private static Map<String, Object> orderedMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generation,
                                  List<String> affected, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, affected, null, List.of(), recommendedAction(code),
                generation, PRODUCER, details);
    }

    private static String recommendedAction(String code) {
        return switch (code) {
            case DIAG_NOT_FOUND -> "Verify the artifact id, or re-index if the project changed.";
            case DIAG_GENERIC_FALLBACK -> "Install a StructureProvider plugin for this kind for richer output.";
            case DIAG_PROVIDER_ERROR -> "Inspect the failing provider; generic fallback was used.";
            case DIAG_TRUNCATED -> "Re-issue with the returned follow-up handles or larger limits.";
            default -> "Review the structure request.";
        };
    }

    private record Sections(List<StructureSection> sections, boolean usedFallback) {
    }
}
