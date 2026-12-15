package io.effective.retrieval.core.runtime.impact.multi;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SeedRange;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** One invocation, framed fields. The partition size and cursor do not change the ordered traversal. */
public final class ImpactFingerprint {
    private final MessageDigest hash;

    private ImpactFingerprint() {
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String of(Path root, String generation, String graph, String epoch, Collection<String> ids,
            RetrievalControls controls, int nodeBudget, Set<String> declaredKinds, DiffSeedRequest diff,
            DiffSummary summary, Map<String, List<SeedRange>> seeds) {
        var key = new ImpactFingerprint();
        key.field("impact:o2:distance-kind-id:member-rollup");
        key.field(root.toAbsolutePath().normalize().toString());
        key.field(generation);
        key.field(graph);
        key.field(epoch);
        key.strings(ids);
        key.number(controls.maxDepth());
        key.number(nodeBudget);
        key.strings(declaredKinds);
        key.strings(controls.allowedLinkTypes());
        key.number(controls.includeLexical() ? 1 : 0);
        key.number(controls.includeMentions() ? 1 : 0);
        key.number(controls.includeMay() ? 1 : 0);
        key.number(controls.includeImportOnly() ? 1 : 0);
        key.field(diff == null ? "explicit" : "diff");
        if (diff != null) key.diff(diff, summary, seeds);
        return HexFormat.of().formatHex(key.hash.digest());
    }

    private void diff(DiffSeedRequest request, DiffSummary summary, Map<String, List<SeedRange>> seeds) {
        field(request.baseRef() == null ? "HEAD" : request.baseRef());
        field(request.headRef());
        strings(request.diffPaths());
        field(summary.baseCommit());
        field(summary.headCommit());
        number(summary.changedFiles());
        number(summary.mappedFiles());
        number(summary.unmappedFiles());
        number(summary.untrackedFiles());
        strings(summary.untrackedPaths());
        number(summary.seedCount());
        number(summary.unmappedTotal());
        number(summary.unmappedByReason().size());
        summary.unmappedByReason().forEach((reason, count) -> {
            field(reason);
            number(count);
        });
        number(summary.unmapped().size());
        for (var region : summary.unmapped()) {
            field(region.path());
            field(region.side());
            number(region.startLine() == null ? -1 : region.startLine());
            number(region.endLine() == null ? -1 : region.endLine());
            field(region.reason());
            field(region.typeId());
        }
        var order = Comparator.comparing(SeedRange::path).thenComparing(SeedRange::side)
                .thenComparingInt(SeedRange::startLine).thenComparingInt(SeedRange::endLine);
        number(seeds.size());
        new TreeMap<>(seeds).forEach((id, ranges) -> {
            field(id);
            number(ranges.size());
            ranges.stream().sorted(order).forEach(range -> {
                field(range.path());
                field(range.side());
                number(range.startLine());
                number(range.endLine());
            });
        });
    }

    private void strings(Collection<String> values) {
        Set<String> sorted = values == null ? Set.of() : new TreeSet<>(values);
        number(sorted.size());
        sorted.forEach(this::field);
    }

    private void field(String value) {
        if (value == null) {
            number(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        number(bytes.length);
        hash.update(bytes);
    }

    private void number(int value) {
        for (int shift = 24; shift >= 0; shift -= 8) hash.update((byte) (value >>> shift));
    }
}
