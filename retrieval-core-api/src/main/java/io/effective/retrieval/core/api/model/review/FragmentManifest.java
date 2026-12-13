package io.effective.retrieval.core.api.model.review;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 232 (RC3.2): the slim MANIFEST that replaces the body-carrying {@link FragmentsSection} in the
 * returned advisory response. It preserves Feature 218's auditability — the caller still knows exactly which
 * source fragments the model reviewed (per-entry {@code fragmentId}/{@code mapsTo}/{@code path}/{@code lines})
 * and how to re-fetch any of them (per-entry {@code mapsTo} plus the section-level {@code followupHandle}) —
 * at a fraction of the bytes, because the bodies are dropped. It is a PURE 1:1 projection of the SAME
 * selected fragment set fed to the executor (FR-001/FR-002/FR-003), so manifest and bodies cannot diverge.
 *
 * @param entries        one entry per selected fragment, in selection order, NO body text
 * @param total          number of entries (== selected fragment count)
 * @param truncated      true when one or more anchors were omitted for budget (copied from the section)
 * @param omittedCount   exact budget-omission count (copied from the section)
 * @param followupHandle a stable {@code get_code_fragment} follow-up handle when truncated, else empty
 */
public record FragmentManifest(
        List<FragmentManifestEntry> entries,
        int total,
        boolean truncated,
        int omittedCount,
        String followupHandle) {

    public FragmentManifest {
        entries = List.copyOf(entries == null ? List.of() : entries);
        followupHandle = followupHandle == null ? "" : followupHandle;
    }

    /**
     * Pure projection: one {@link FragmentManifestEntry} per fragment in {@code full} (dropping {@code text},
     * computing {@code byteCount} as the UTF-8 length of the body), {@code total} = the entry count, and
     * {@code truncated}/{@code omittedCount}/{@code followupHandle} copied verbatim from the section.
     */
    public static FragmentManifest of(FragmentsSection full) {
        List<FragmentManifestEntry> out = new ArrayList<>();
        for (ReviewFragment f : full.fragments()) {
            int byteCount = f.text() == null ? 0 : f.text().getBytes(StandardCharsets.UTF_8).length;
            out.add(new FragmentManifestEntry(f.fragmentId(), f.mapsTo(), f.path(), f.lines(), f.language(),
                    byteCount));
        }
        return new FragmentManifest(out, out.size(), full.truncated(), full.omittedCount(),
                full.followupHandle());
    }
}
