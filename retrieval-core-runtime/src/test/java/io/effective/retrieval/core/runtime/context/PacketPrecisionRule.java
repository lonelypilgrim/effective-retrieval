package io.effective.retrieval.core.runtime.context;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 341 (ROADMAP #168) — the rule half. Pure: no clock, no filesystem, no network.
 *
 * <p>Applies the pre-registered floor to an already-computed {@link PacketPrecisionMeasure.Aggregate}
 * and decides which of the two closed scorecard variants is legal. It never computes the aggregate
 * itself, so no quantity is both produced and scored in one place.
 */
final class PacketPrecisionRule {

    /** The roster is frozen at 66 queries; FR-011's partition is asserted against this. */
    static final int ROSTER_SIZE = 66;

    static final String REASON_NO_ELIGIBLE_INTERSECTION = "no_eligible_intersection";
    static final String REASON_FLOOR_NOT_EXPRESSIBLE = "floor_not_expressible";

    private PacketPrecisionRule() {
    }

    /**
     * The ratchet rule, fixed before any live number exists.
     *
     * <p>Feature 322 pinned 33 per-module coverage overrides at exactly {@code floor(measured, 2dp)}
     * raise-only, and feature 324 is an explicit raise-only ratchet. What is pre-registered here is
     * the <b>derivation</b>, not a constant — which is what pre-registration can honestly mean when
     * the spec also requires the floor to come from a post-336 measurement.
     *
     * <p><b>Honest limitation, stated and accepted</b> (feature 324's disposition): a ratchet does not
     * assert that current packet precision is good. It asserts only that it must not get worse, and it
     * cannot fail on a tree that is already imprecise. The per-query minimum and the below-floor count
     * are published beside the gated mean as the raw material for a successor that wants an absolute
     * bar.
     */
    static double deriveFloor(double macroMean) {
        return BigDecimal.valueOf(macroMean).setScale(2, RoundingMode.FLOOR).doubleValue();
    }

    /**
     * Whether a floor may legally be pinned.
     *
     * <p><b>Both conjuncts, and the first one is not the eligible-set size.</b> Keying on the size
     * would let an all-miss eligible set — eligible queries exist, every per-query precision 0 —
     * derive {@code floor(0.0) = 0.00}, emit the gated variant, and pass {@code macroMean >= 0.00}
     * trivially and permanently. The second conjunct exists because {@code deriveFloor} cannot express
     * a binding floor below {@code 0.01}: in the band {@code 0 < mean < 0.01} a pinned floor would be
     * {@code 0.00}, which every possible mean satisfies.
     *
     * <p>Both causes route to the same vacuity document, so exactly one closed variant is producible
     * for any measurement and a {@code 0.00} floor is unreachable by construction rather than rejected
     * after the fact.
     */
    static boolean floorIsLegal(PacketPrecisionMeasure.Aggregate aggregate) {
        if (aggregate.eligibleIntersectingCount() == 0 || aggregate.macroMean() == null) {
            return false;
        }
        return deriveFloor(aggregate.macroMean()) > 0.0;
    }

    /** Which cause routed a measurement to the vacuity variant, or {@code null} when it did not. */
    static String vacuityReason(PacketPrecisionMeasure.Aggregate aggregate) {
        if (aggregate.eligibleIntersectingCount() == 0) {
            return REASON_NO_ELIGIBLE_INTERSECTION;
        }
        if (aggregate.macroMean() == null || deriveFloor(aggregate.macroMean()) <= 0.0) {
            return REASON_FLOOR_NOT_EXPRESSIBLE;
        }
        return null;
    }

    /** Eligible queries scoring strictly below the floor. Needs a floor, so it lives here. */
    static int countBelowFloor(List<PacketPrecisionMeasure.QueryRecord> records, double floorValue) {
        int below = 0;
        for (PacketPrecisionMeasure.QueryRecord r : records) {
            // Null-guarded: eligible implies a non-null precision via score(), but a hand-built
            // roster can violate that, and an NPE would mask it instead of surfacing it.
            if (r.eligible() && r.precision() != null && r.precision() < floorValue) {
                below++;
            }
        }
        return below;
    }

    /**
     * FR-011's partition, as violations rather than a boolean.
     *
     * <p>Asserted as more than the count identity on purpose: the counts can sum to 66 while
     * {@code queries[]} is short, and {@code additionalProperties: false} on the item schema cannot
     * see a short array. So the row count, the id uniqueness and the reason-iff-ineligible invariant
     * are all checked here.
     *
     * @return an empty list when the partition holds; otherwise one message per violation.
     */
    static List<String> partitionViolations(List<PacketPrecisionMeasure.QueryRecord> records) {
        List<String> problems = new ArrayList<>();
        if (records.size() != ROSTER_SIZE) {
            problems.add("expected " + ROSTER_SIZE + " query rows, found " + records.size());
        }

        List<String> ids = new ArrayList<>();
        int eligible = 0;
        int notApplicable = 0;
        int undefined = 0;
        for (PacketPrecisionMeasure.QueryRecord r : records) {
            if (ids.contains(r.queryId())) {
                problems.add("duplicate queryId " + r.queryId());
            }
            ids.add(r.queryId());

            if (r.eligible() && r.precision() == null) {
                problems.add(r.queryId() + ": eligible rows must carry a precision");
            }
            boolean hasReason = r.exclusionReason() != null;
            if (r.eligible() == hasReason) {
                problems.add(r.queryId() + ": exclusionReason must be present iff the query is "
                        + "ineligible (eligible=" + r.eligible() + ", reason=" + r.exclusionReason() + ")");
            }
            if (r.eligible()) {
                eligible++;
            } else if (PacketPrecisionMeasure.EXCLUSION_NOT_APPLICABLE.equals(r.exclusionReason())) {
                notApplicable++;
            } else if (PacketPrecisionMeasure.EXCLUSION_UNDEFINED_DENOMINATOR.equals(r.exclusionReason())) {
                undefined++;
            }
        }

        int sum = eligible + notApplicable + undefined;
        if (sum != ROSTER_SIZE) {
            problems.add("eligible(" + eligible + ") + notApplicable(" + notApplicable + ") + undefined("
                    + undefined + ") = " + sum + ", expected " + ROSTER_SIZE);
        }
        return problems;
    }

    /**
     * The gate itself: is the live macro mean at or above the pinned floor?
     *
     * <p>This is the only comparison that can go red on a regression, and it is deliberately the
     * <i>only</i> thing this method does. The floor's own legitimacy — that its value really is
     * {@code deriveFloor(sourceMacroMean)}, and that {@code sourceMacroMean} really is the EC-4 mean
     * inside the digested report — is checked separately, because folding the two together would let a
     * hand-picked floor satisfy a comparison against itself.
     */
    static boolean meetsFloor(double macroMean, double floorValue) {
        return macroMean >= floorValue;
    }

    /** Whether a committed {@code floor.json} value is exactly the ratchet of its recorded source. */
    static boolean floorMatchesSource(double floorValue, double sourceMacroMean) {
        return Double.compare(floorValue, deriveFloor(sourceMacroMean)) == 0;
    }
}
