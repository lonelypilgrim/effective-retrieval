package io.effective.retrieval.core.runtime.explain;

import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Feature 530: proof helpers shared by the reverse-hop tests over {@link ReverseHopWalkFixture}. */
final class ReverseHopProofs {

    /** An evidence record without its response-local id: what a hop's evidence says, independent of numbering. */
    record Cited(String artifactId, String sourcePath, Integer lineStart, Integer lineEnd, String reason,
            String confidence, String producer) {
    }

    /** Everything a hop says about its link, except the walk-order ids and the marker. */
    record LinkFacts(String confidence, String invocationForm, String targetResolution, List<String> linkSites,
            String linkFields, List<Cited> evidence) {
    }

    private final Path root;
    private final LinkFieldProjection projection;

    ReverseHopProofs(Path root, LinkFieldProjection projection) {
        this.root = root;
        this.projection = projection;
    }

    ProofTrace explain(String from, String to, String direction, int maxDepth, int maxPaths) {
        return explain(from, to, direction, maxDepth, maxPaths, ExplainRelatedRequest.STYLE_PROOF);
    }

    ProofTrace explain(String from, String to, String direction, int maxDepth, int maxPaths, String style) {
        return new ExplainRelatedFormatter(ReverseHopWalkFixture.service(root, projection), null)
                .formatTargetMode(new ExplainRelatedRequest(from, to, style, maxPaths, maxDepth, direction));
    }

    /** The single hop of the single path of a one-hop proof. */
    ProofHop onlyHop(ProofTrace trace) {
        if (trace.paths().size() != 1 || trace.paths().getFirst().hops().size() != 1) {
            throw new AssertionError("expected one one-hop path, got " + trace.paths());
        }
        return trace.paths().getFirst().hops().getFirst();
    }

    static List<Cited> cited(ProofTrace trace, ProofHop hop) {
        Map<String, EvidenceRecord> byId = trace.evidencePacket().stream()
                .collect(Collectors.toMap(EvidenceRecord::id, Function.identity()));
        return hop.evidenceRefs().stream().map(byId::get)
                .map(r -> new Cited(r.artifactId(), r.sourcePath(), r.lineStart(), r.lineEnd(), r.reason(),
                        r.confidence(), r.producer()))
                .toList();
    }

    static LinkFacts facts(ProofTrace trace, ProofHop hop) {
        return new LinkFacts(hop.confidence(), hop.invocationForm(), hop.targetResolution(), hop.linkSites(),
                hop.linkFields() == null ? null : String.valueOf(hop.linkFields()), cited(trace, hop));
    }
}
