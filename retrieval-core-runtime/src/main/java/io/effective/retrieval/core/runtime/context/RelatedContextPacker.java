package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** Packs the highest-value related resources and paths using their finalized wire size. */
public final class RelatedContextPacker {
    static final String SIZE_BOUND = "maxResponseSize";

    public RelatedContextResponse pack(RelatedContextResponse full, int maxResponseSize) {
        return pack(full, maxResponseSize, UnaryOperator.identity());
    }

    RelatedContextResponse pack(RelatedContextResponse full, int limit,
            UnaryOperator<RelatedContextResponse> finalizePacket) {
        Sized complete = measure(full, finalizePacket);
        if (complete.fits(limit)) {
            return complete.packet();
        }
        List<RankedResource> resources = full.rankedResources();
        List<RelationshipPath> allPaths = withServedEndpoints(full.relationshipPaths(), resources);
        Sized noHints = measure(trim(full, resources, allPaths, full.uncertainty()), finalizePacket);
        if (noHints.fits(limit)) {
            return noHints.packet();
        }
        if (resources.isEmpty()) {
            List<UncertaintyNote> floorNotes = emptyFloorNotes(full);
            return floorNotes.equals(full.uncertainty()) ? noHints.packet()
                    : measure(trim(full, resources, allPaths, floorNotes), finalizePacket).packet();
        }

        String top = resources.getFirst().artifactId();
        List<RelationshipPath> orderedPaths = allPaths.stream()
                .sorted(Comparator.comparing(path -> !touches(path, top))).toList();
        Sized primary = null;
        int reserved = -1;
        int minimumRows = 1;
        if (!orderedPaths.isEmpty() && touches(orderedPaths.getFirst(), top)) {
            RelationshipPath path = orderedPaths.getFirst();
            int endpoint = endpointIndex(resources, path, top);
            int requiredRows = endpoint == 0 ? 1 : 2;
            primary = requiredRows == resources.size() && allPaths.size() == 1
                    ? noHints
                    : measure(trim(full, select(resources, requiredRows, endpoint), List.of(path),
                            full.uncertainty()), finalizePacket);
            if (primary.fits(limit)) {
                reserved = endpoint;
                minimumRows = requiredRows;
            }
        }

        Sized floor = noHints;
        int minimumPaths = reserved < 0 ? 0 : 1;
        for (int count = resources.size(); count >= minimumRows; count--) {
            List<RankedResource> rows = select(resources, count, reserved);
            List<RelationshipPath> eligible = withServedEndpoints(orderedPaths, rows);
            for (int paths = eligible.size(); paths >= minimumPaths; paths--) {
                if (count == resources.size() && paths == allPaths.size()) {
                    continue; // Already measured with the same rows and paths.
                }
                if (primary != null && paths == 1 && rows.equals(primary.packet().rankedResources())
                        && eligible.getFirst().equals(primary.packet().relationshipPaths().getFirst())) {
                    if (reserved >= 0) {
                        return primary.packet();
                    }
                    continue;
                }
                floor = measure(trim(full, rows, eligible.subList(0, paths), full.uncertainty()), finalizePacket);
                if (floor.fits(limit)) {
                    return floor.packet();
                }
            }
        }
        return floor.packet(); // Explicit irreducible floor.
    }

    private static List<UncertaintyNote> emptyFloorNotes(RelatedContextResponse full) {
        if (full.diagnostics().stream().noneMatch(note -> "related.low_signal".equals(note.code()))) {
            return full.uncertainty();
        }
        return full.uncertainty().stream().filter(note -> !"low_signal".equals(note.code())).toList();
    }

    private static boolean touches(RelationshipPath path, String id) {
        return id.equals(path.sourceId()) || id.equals(path.targetId());
    }

    private static int endpointIndex(List<RankedResource> resources, RelationshipPath path, String top) {
        String endpoint = top.equals(path.sourceId()) ? path.targetId() : path.sourceId();
        for (int i = 0; i < resources.size(); i++) {
            if (endpoint.equals(resources.get(i).artifactId())) {
                return i;
            }
        }
        throw new IllegalStateException("Primary path endpoint is absent");
    }

    private static List<RankedResource> select(List<RankedResource> resources, int count, int reserved) {
        if (reserved < count) {
            return resources.subList(0, count);
        }
        List<RankedResource> rows = new ArrayList<>(resources.subList(0, count - 1));
        rows.add(resources.get(reserved).withRank(count));
        return rows;
    }

    private static List<RelationshipPath> withServedEndpoints(List<RelationshipPath> paths,
            List<RankedResource> rows) {
        Set<String> ids = rows.stream().map(RankedResource::artifactId).collect(Collectors.toSet());
        return paths.stream().filter(path -> ids.contains(path.sourceId()) && ids.contains(path.targetId())).toList();
    }

    private static RelatedContextResponse trim(RelatedContextResponse full, List<RankedResource> rows,
            List<RelationshipPath> paths, List<UncertaintyNote> uncertainty) {
        Set<String> refs = new LinkedHashSet<>();
        rows.forEach(row -> refs.addAll(row.evidenceRefs()));
        paths.forEach(path -> path.path().forEach(hop -> refs.addAll(hop.evidenceRefs())));
        List<EvidenceRecord> evidence = full.evidencePacket().stream().filter(e -> refs.contains(e.id())).toList();
        int omittedRows = full.rankedResources().size() - rows.size();
        int omittedLinks = hopCount(full.relationshipPaths()) - hopCount(paths);
        int omittedEvidence = full.evidencePacket().size() - evidence.size();
        int omittedPaths = full.relationshipPaths().size() - paths.size();
        List<String> next = omittedRows + omittedLinks + omittedEvidence + omittedPaths == 0
                ? List.of() : List.of("Raise maxResponseSize and rerun");
        var omitted = new OmittedAccount(omittedRows, omittedLinks, omittedEvidence, omittedPaths, SIZE_BOUND, next);
        return new RelatedContextResponse(full.prompt(), full.interpretedIntent(), full.intentConfidence(),
                full.intentEvidence(), full.generationId(), full.snapshotId(), full.freshness(),
                RelatedContextSummary.compact(full.interpretedIntent(), rows.size(), paths.size(), evidence.size()),
                full.completeness(), rows, paths, evidence, uncertainty, List.of(), omitted, full.diagnostics());
    }

    private static int hopCount(List<RelationshipPath> paths) {
        return paths.stream().mapToInt(path -> path.path().size()).sum();
    }

    private static Sized measure(RelatedContextResponse packet, UnaryOperator<RelatedContextResponse> finalizePacket) {
        RelatedContextResponse finalPacket = finalizePacket.apply(packet);
        return new Sized(finalPacket, serialize(finalPacket).length);
    }

    private record Sized(RelatedContextResponse packet, int bytes) {
        boolean fits(int limit) {
            return bytes <= limit;
        }
    }

    static byte[] serialize(Object packet) {
        return ResponseJson.toJson(packet).getBytes(StandardCharsets.UTF_8);
    }
}
