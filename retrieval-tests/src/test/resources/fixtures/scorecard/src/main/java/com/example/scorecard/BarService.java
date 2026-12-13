package com.example.scorecard;

/**
 * Feature 121 scorecard fixture — the type+member ranking COLLISION class (I2/T016).
 *
 * <p>{@code loadFoo()} is an EXACT member-name collision with {@link FooService#loadFoo()} (same
 * method name, same simple-type-ladder shape — both plain {@code public String} no-arg methods on a
 * plain {@code *Service} class), mirroring the 119 {@code MemberQueryRanker} collision shape. The
 * query "FooService loadFoo" names ONE type, so the ranker MUST discriminate: FooService.loadFoo()
 * scores type EXACT and ranks top-1 while BarService.loadFoo() scores type SPLIT_ONLY and ranks
 * strictly below at a pinned rank index (I2 — assert the EXACT sibling rank, not just "below").
 *
 * <p>{@code BarServiceTest} (the T001 c2 BOTH-naming-AND-call subject) BDD-resolves to THIS class by
 * naming convention (a naming-only {@code tests} link) while calling {@link PaymentService#charge()},
 * so that coverage subject carries namingOnlyCount &gt; 0 AND callEvidenceCount &gt; 0 — the only place
 * the strict call-vs-naming inequality/ratio is non-vacuous (I1).
 */
public class BarService {

    public String loadFoo() {
        return "bar";
    }
}
