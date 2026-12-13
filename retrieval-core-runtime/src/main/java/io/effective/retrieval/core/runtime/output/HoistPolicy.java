package io.effective.retrieval.core.runtime.output;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 407 (FR-008, FR-009) — the policy {@link ArrayDefaultsHoister} applies.
 *
 * @param minArraySize     arrays of maps smaller than this are never hoisted
 * @param dissenterDivisor a key hoists when at most {@code floor(N / dissenterDivisor)} elements carry a
 *                         value other than the modal one; dissenting elements keep their own value
 * @param neverHoisted     top-level keys never written into a {@code <key>Defaults} sibling (row identity,
 *                         and every key of {@code nestedAllowlist}, which is descended into instead)
 * @param nestedAllowlist  nested record key → the scalar keys inside it the same rule applies to, written
 *                         under {@code <key>Defaults.<nested>}
 * @param exemptArrayKeys  array keys never hoisted at all
 */
public record HoistPolicy(int minArraySize, int dissenterDivisor, Set<String> neverHoisted,
                          Map<String, Set<String>> nestedAllowlist, Set<String> exemptArrayKeys) {

    /**
     * The shipped policy. {@code location} is descended into for its two precision keys only: every
     * {@code <key>Defaults} reader in the repository merged one level before 407, and a hoisted
     * {@code path}/{@code startLine}/{@code endLine} would vanish for all of them (research R4). Arrays
     * keyed {@code artifacts} are the grouped search page's members, hoisted page-wide into
     * {@code artifactDefaults} instead (research R5).
     */
    public static final HoistPolicy DEFAULT = new HoistPolicy(
            ArrayDefaultsHoister.DEFAULT_MIN_ARRAY_SIZE, 10,
            Set.of("id", "name", "qualifiedName", "location"),
            Map.of("location", Set.of("coordinateSource", "rangePrecision")),
            Set.of("artifacts"));

    public HoistPolicy {
        if (minArraySize < 1) {
            throw new IllegalArgumentException("minArraySize must be >= 1, got " + minArraySize);
        }
        if (dissenterDivisor < 1) {
            throw new IllegalArgumentException("dissenterDivisor must be >= 1, got " + dissenterDivisor);
        }
        neverHoisted = Set.copyOf(Objects.requireNonNull(neverHoisted, "neverHoisted"));
        nestedAllowlist = Map.copyOf(Objects.requireNonNull(nestedAllowlist, "nestedAllowlist"));
        exemptArrayKeys = Set.copyOf(Objects.requireNonNull(exemptArrayKeys, "exemptArrayKeys"));
        // A descended key the generic pass could also hoist whole would be written to <key>Defaults and
        // then overwritten by its nested defaults, losing its other fields.
        for (String nested : nestedAllowlist.keySet()) {
            if (!neverHoisted.contains(nested)) {
                throw new IllegalArgumentException("nestedAllowlist key '" + nested + "' must also be in neverHoisted");
            }
        }
    }

    /** The same policy with another minimum array size. */
    public HoistPolicy withMinArraySize(int size) {
        return new HoistPolicy(size, dissenterDivisor, neverHoisted, nestedAllowlist, exemptArrayKeys);
    }

    /** The most elements that may dissent from the modal value of an {@code n}-element array. */
    public int maxDissenters(int n) {
        return n / dissenterDivisor;
    }
}
