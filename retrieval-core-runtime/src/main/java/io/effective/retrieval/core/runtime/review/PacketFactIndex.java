package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.ArchitectureSection;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.DeterministicZone;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Feature 223 (F5-lite): a pure, deterministic index of the canonical FACT keys present in an assembled
 * {@link ReviewPacket} — the per-target {@link ArchitectureSection}s and the zone-level {@link ClaimCheck}s.
 *
 * <p>It widens advisory grounding (see {@link CitedIdVerifier}) so a citation that names a REAL packet fact
 * (e.g. {@code architecture:module:api}, {@code architecture:instability:0.1666…},
 * {@code claimChecks:no-cycle:java.class:Foo}) resolves exactly like a real artifact id, WITHOUT letting a
 * fabricated fact resolve (value-exact for instability; blank module/role/subject never produce a degenerate
 * key; bare un-namespaced tokens never resolve).
 *
 * <p>Key construction (packet-WIDE — every target contributes, D6):
 * <ul>
 *   <li>{@code module:<m>} when {@code module} is non-blank</li>
 *   <li>{@code role:<r>} when {@code role} is non-blank</li>
 *   <li>{@code instability:<Double.toString(value)>} when instability is present (value-exact, D2)</li>
 *   <li>{@code cyclic:<true|false>} (always when an architecture section is present, D7)</li>
 *   <li>{@code claim:<type>:<subject>} for each claim check whose subject is non-blank</li>
 * </ul>
 */
final class PacketFactIndex {

    private static final String ARCHITECTURE_PREFIX = "architecture:";
    private static final String CLAIM_CHECKS_PREFIX = "claimChecks:";
    private static final String CLAIM_PREFIX = "claim:";

    private final Set<String> keys;

    private PacketFactIndex(Set<String> keys) {
        this.keys = keys;
    }

    /** Build the fact index from an assembled packet's deterministic zone. Null-safe → empty index. */
    static PacketFactIndex of(ReviewPacket packet) {
        if (packet == null) {
            return new PacketFactIndex(Set.of());
        }
        DeterministicZone zone = packet.deterministic();
        if (zone == null) {
            return new PacketFactIndex(Set.of());
        }
        return of(zone.targets(), zone.claimChecks());
    }

    /** Build the fact index from per-target reviews + zone-level claim checks. Null-safe → empty index. */
    static PacketFactIndex of(List<TargetReview> reviews, List<ClaimCheck> claimChecks) {
        Set<String> keys = new LinkedHashSet<>();
        if (reviews != null) {
            for (TargetReview review : reviews) {
                if (review == null) {
                    continue;
                }
                ArchitectureSection arch = review.architecture();
                if (arch == null) {
                    continue;
                }
                if (!arch.module().isBlank()) {
                    keys.add("module:" + arch.module());
                }
                if (!arch.role().isBlank()) {
                    keys.add("role:" + arch.role());
                }
                if (arch.instability() != null) {
                    keys.add("instability:" + Double.toString(arch.instability().value()));
                }
                keys.add("cyclic:" + arch.cyclic());
            }
        }
        if (claimChecks != null) {
            for (ClaimCheck check : claimChecks) {
                if (check == null) {
                    continue;
                }
                if (!check.subject().isBlank()) {
                    keys.add("claim:" + check.type() + ":" + check.subject());
                }
            }
        }
        return new PacketFactIndex(keys);
    }

    /**
     * Normalize a raw citation to the index's canonical key space (critique I-2):
     * <ol>
     *   <li>trim;</li>
     *   <li>if it starts with {@code architecture:}, strip exactly that one prefix;</li>
     *   <li>else if it starts with {@code claimChecks:}, replace exactly that one leading prefix with
     *       {@code claim:};</li>
     *   <li>else return the trimmed string unchanged.</li>
     * </ol>
     * The interior is NEVER mutated (no split, no global replace, no whitespace-collapse) — a claim subject
     * itself contains colons and must survive intact. Case-sensitive.
     */
    static String normalize(String citedId) {
        String n = citedId.trim();
        if (n.startsWith(ARCHITECTURE_PREFIX)) {
            return n.substring(ARCHITECTURE_PREFIX.length());
        }
        if (n.startsWith(CLAIM_CHECKS_PREFIX)) {
            return CLAIM_PREFIX + n.substring(CLAIM_CHECKS_PREFIX.length());
        }
        return n;
    }

    /** Whether {@code normalizedKey} (output of {@link #normalize}) is a resolvable packet fact. */
    boolean contains(String normalizedKey) {
        return keys.contains(normalizedKey);
    }
}
