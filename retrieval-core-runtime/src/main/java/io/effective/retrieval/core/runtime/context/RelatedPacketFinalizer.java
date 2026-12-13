package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.structure.CompletenessView.BoundRef;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** Adds the metadata that belongs to the exact packet being sized. */
final class RelatedPacketFinalizer implements UnaryOperator<RelatedContextResponse> {
    private final boolean changeSurfaces;
    private final NegativeClaimPosture posture;
    private final List<BoundRef> baseBounds;
    private final List<DiagnosticNote> queryDiagnostics;

    RelatedPacketFinalizer(boolean changeSurfaces, NegativeClaimPosture posture, List<QueryBound> queryBounds,
            List<BoundRef> graphBounds) {
        this.changeSurfaces = changeSurfaces;
        this.posture = posture;
        this.baseBounds = new ArrayList<>(graphBounds);
        queryBounds.stream().map(CompletenessViewMapper::queryShapeBound).forEach(baseBounds::add);
        this.queryDiagnostics = queryBounds.stream()
                .map(bound -> DiagnosticNote.info(bound.reason(), boundMessage(bound))).toList();
    }

    @Override
    public RelatedContextResponse apply(RelatedContextResponse packet) {
        List<BoundRef> bounds = new ArrayList<>(baseBounds);
        if (RelatedContextPacker.SIZE_BOUND.equals(packet.omitted().reason())) {
            bounds.add(CompletenessViewMapper.bound(RelatedContextPacker.SIZE_BOUND, null));
        }
        var completeness = CompletenessPayload.of(CompletenessViewMapper.toView(
                packet.rankedResources().isEmpty(), bounds, posture));

        List<DiagnosticNote> diagnostics = new ArrayList<>(packet.diagnostics());
        if (changeSurfaces) {
            int count = (int) packet.rankedResources().stream().filter(row -> row.changeSurface() == null)
                    .filter(row -> RelatedContextHintPlanner.isMethodKind(row.kind())).count();
            if (count > 0) {
                diagnostics.add(DiagnosticNote.info(RelatedContextAssembler.CHANGE_SURFACE_OMITTED,
                        count + " method resource(s) in this packet carry no embedded changeSurface; "
                                + "call assemble_fix_context with the artifactId of any of them for its change "
                                + "surface.", count));
            }
        }
        diagnostics.addAll(queryDiagnostics);
        if (completeness == null && diagnostics.equals(packet.diagnostics())) {
            return packet;
        }
        return new RelatedContextResponse(packet.prompt(), packet.interpretedIntent(), packet.intentConfidence(),
                packet.intentEvidence(), packet.generationId(), packet.snapshotId(), packet.freshness(),
                packet.summary(), completeness, packet.rankedResources(), packet.relationshipPaths(),
                packet.evidencePacket(), packet.uncertainty(), packet.followUpHints(), packet.omitted(), diagnostics);
    }

    private static String boundMessage(QueryBound bound) {
        if (bound.minimumMatchingNameLength() != null) {
            return "The contains-match candidate generation was skipped for this query: the search "
                    + "engine could not compile it. A match would have required an artifact name of at "
                    + "least " + bound.minimumMatchingNameLength() + " characters.";
        }
        if (bound.retained() == 0) {
            // A skipped SUB-SEARCH, not dropped terms. Rendering these as "kept 0 of 1 query terms"
            // described a loss that did not happen — the tier ran zero times, it did not drop a term.
            return "One retrieval stage was skipped for this query: the search engine could not "
                    + "execute it within its clause limit. Its results are absent from this answer.";
        }
        return "Kept " + bound.retained() + " of " + (bound.retained() + bound.dropped())
                + " query terms at this stage; " + bound.dropped() + " were dropped to stay within the "
                + "search engine's clause limit.";
    }
}
