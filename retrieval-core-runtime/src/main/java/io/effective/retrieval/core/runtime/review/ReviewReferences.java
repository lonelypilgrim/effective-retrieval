package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestReferenceEvidence;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;

/** Last-priority, whole class witnesses on packet-only answers. Never modify executor input or legacy slots. */
final class ReviewReferences {
    private ReviewReferences() {}

    static ReviewPacket attach(ReviewPacket packet, GraphSnapshot snapshot, Path root,
                               List<ReviewTarget> requested, ReviewControls controls) {
        if (!TestReferenceEvidence.enabled()) return packet;
        var targets = packet.deterministic().targets();
        var slots = new TreeMap<String,Integer>();
        for (int i = 0; i < targets.size(); i++) {
            var t = targets.get(i);
            if (t.coverage() != null && "ok".equals(t.coverage().status())
                    && TestReferenceEvidence.eligibleSubject(snapshot, t.artifactId())
                    && requested.contains(new ReviewTarget(t.artifactId(),TargetKind.ARTIFACT_ID)))
                slots.putIfAbsent(t.artifactId(),i);
        }
        var refs = TestReferenceEvidence.forRequest(root,new IndexingManifestStore(),snapshot,
                List.copyOf(slots.keySet()), controls.minConfidence());
        if (refs == null) return packet;
        var accepted = new HashMap<Integer,TestReferences>();
        int remaining = controls.maxContextItems() - targets.stream().mapToInt(ReviewContextAssembler::itemCount).sum();
        int limit = Math.min(262144,controls.maxResponseSize());
        ReviewPacket result = packet;
        for (var entry : slots.entrySet()) {
            int slot = entry.getValue();
            var items = refs.items().stream().filter(r -> r.subjectId().equals(entry.getKey())).toList();
            if (items.isEmpty() && !refs.partial()) continue;
            var section = new TestReferences(items,refs.partial());
            var coverage = targets.get(slot).coverage();
            int free = controls.perSectionCap() - coverage.coveringTests().size() - coverage.uncoveredCallees().size();
            int grant = Math.max(0,Math.min(items.size(),Math.min(remaining,free)));
            for (int keep = grant; keep >= 0; --keep) {
                accepted.put(slot,section.prefix(keep));
                var choice = ReviewPacketWire.withStampedByteSize(new ReviewPacket(packet.meta(),
                        packet.deterministic(),packet.advisory(),packet.fragments(),packet.fragmentManifest(),accepted));
                int size = choice.meta().bounds().serializedByteSize();
                if (size > 0 && size <= limit) {
                    result = choice;
                    remaining -= keep;
                    break;
                }
                accepted.remove(slot);
            }
        }
        return result;
    }
}
