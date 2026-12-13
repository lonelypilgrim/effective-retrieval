package io.effective.retrieval.core.runtime.fixcontext.packing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Feature 156 — the pure integer-{@code long} priority scorer + the strictly FIRST-FIT whole-group selection
 * helper (FR-002/FR-003/FR-004). The priority is
 * {@code P = multiplicity * ((conf_bp * role_bp) / 10000)} with multiplicity OUTSIDE the lossy division
 * (G2-M2: keeping multiplicity inside would collapse mult-1→0). There is NO {@code 1/(k+hop)} decay term
 * (C-2) and NO fractional arithmetic — integer {@code long} only (M-4, the 153 non-determinism lesson).
 *
 * <p>References roles/links/kinds as STRINGS only (constitution I); imports NO plugin package.
 */
public final class PackingPriority {

    /** The bp normalizer — {@code conf_bp} and {@code role_bp} are basis points (10000 == 1.0×). */
    private static final long BP = 10000L;

    private PackingPriority() {
    }

    /**
     * The group priority. {@code multiplicity} (the group's call-site count) is multiplied AFTER the
     * {@code (conf_bp * role_bp) / 10000} base is computed (integer-truncating once), so multiplicity is never
     * swallowed by the division. All intermediate products are {@code long}.
     */
    public static long score(int multiplicity, String confidenceBand, int roleBp, PackingWeights weights) {
        long confBp = confBp(confidenceBand, weights);
        long base = (confBp * roleBp) / BP;
        return (long) multiplicity * base;
    }

    /** The FR-004 confidence basis points (config-overridable; PINNED defaults; closed switch with else). */
    public static int confBp(String confidenceBand, PackingWeights weights) {
        return weights.confBp(confidenceBand);
    }

    /**
     * The active {@code scoreBasis} for the fix-context (P-wired) surface: multiplicity is always the primary
     * signal; {@code +confidence} when ≥2 confidence bands appear in the truncated set; {@code +role} when a
     * non-neutral role contributed (FR-009/G2-H4).
     */
    public static String scoreBasis(boolean confidenceVaries, boolean roleContributed) {
        if (confidenceVaries && roleContributed) {
            return "multiplicity+confidence+role";
        }
        if (confidenceVaries) {
            return "multiplicity+confidence";
        }
        if (roleContributed) {
            return "multiplicity+role";
        }
        return "multiplicity";
    }

    /**
     * A scored selection group: its {@code bandRank} (the PRIMARY confidence-band tier — lower == higher
     * confidence; FR-006 keeps the band primary so a HEURISTIC group can NEVER be selected over an EXACT
     * group regardless of multiplicity), its within-band priority {@code p}, the existing-key ordinal
     * {@code keyOrdinal} (the final tie-break — lower wins, preserving the existing lexicographic order), and
     * its edge items in their existing display order.
     */
    public record Group<T>(int bandRank, long p, int keyOrdinal, List<T> edges) {
        public Group {
            edges = List.copyOf(edges);
        }

        /** Convenience for a single-band test fixture (bandRank 0). */
        public Group(long p, int keyOrdinal, List<T> edges) {
            this(0, p, keyOrdinal, edges);
        }

        public int size() {
            return edges.size();
        }
    }

    /** The outcome of {@link #selectFirstFit}: the kept edges (existing order within each group) + counts. */
    public record Selection<T>(List<T> kept, int droppedGroupCount, boolean overLargeTrimmed) {
        public Selection {
            kept = List.copyOf(kept);
        }
    }

    /**
     * Selection order: confidence band PRIMARY (asc — higher-confidence bands first, FR-006 cross-band guard),
     * then priority desc WITHIN the band, then the existing key ordinal asc (a strict total order). Because
     * band is primary, multiplicity refines selection WITHIN a band but a lower-confidence group is never
     * pulled above a higher-confidence one (the HEURISTIC-never-above-EXACT guarantee).
     */
    private static final Comparator<Group<?>> SELECTION_ORDER =
            Comparator.<Group<?>>comparingInt(g -> g.bandRank())
                    .thenComparingLong(g -> -g.p())
                    .thenComparingInt(g -> g.keyOrdinal());

    /**
     * Strictly FIRST-FIT whole-group selection (FR-002 steps 3-5): admit groups in {@code (P desc, keyOrdinal
     * asc)} order while {@code running + nextGroupSize ≤ cap}; the FIRST group that would overflow STOPS
     * selection — later (lower-priority) groups are NEVER pulled forward to backfill residual headroom (no
     * best-fit). When the SINGLE highest-priority group alone exceeds the cap, it is admitted and its edges are
     * trimmed to the cap by the edge-prefix (the group's edges are already in their existing order) — a
     * non-empty input never returns empty. The kept edges of admitted groups are appended in their existing
     * order; the CALLER re-emits the whole kept set in the global existing order.
     */
    public static <T> Selection<T> selectFirstFit(List<Group<T>> groups, int cap) {
        List<Group<T>> ordered = new ArrayList<>(groups);
        ordered.sort(SELECTION_ORDER);
        List<T> kept = new ArrayList<>();
        int admitted = 0;
        boolean overLargeTrimmed = false;
        boolean stopped = false;
        for (Group<T> group : ordered) {
            if (stopped) {
                break;
            }
            int running = kept.size();
            if (running + group.size() <= cap) {
                kept.addAll(group.edges());
                admitted++;
            } else if (running == 0) {
                // The single highest-priority group alone exceeds the cap → admit + edge-prefix trim to cap.
                kept.addAll(group.edges().subList(0, cap));
                admitted++;
                overLargeTrimmed = true;
                stopped = true; // nothing else can fit.
            } else {
                stopped = true; // FIRST-FIT: the first overflow STOPS selection (no backfill).
            }
        }
        int droppedGroups = ordered.size() - admitted;
        return new Selection<>(kept, droppedGroups, overLargeTrimmed);
    }
}
