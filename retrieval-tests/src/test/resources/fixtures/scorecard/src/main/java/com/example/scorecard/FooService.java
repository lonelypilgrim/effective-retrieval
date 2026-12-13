package com.example.scorecard;

/**
 * Feature 121 scorecard fixture — primary coverage + ranking target.
 *
 * <p>{@code loadFoo()} is the type+member ranking target (T016) AND the covers/covered_by
 * coverage target with REAL call evidence (T004/T005), because {@code FooServiceTest#shouldLoadFoo}
 * calls it through its java.method sibling. The member name {@code loadFoo} shares the camelCase token
 * {@code foo} with the type {@code FooService}, so the 119 multi-token probe (which wildcards the
 * leading-token splits against {@code nameNormalized}) actually selects the candidate and the
 * field-aware ladder scores it — exercising the real 119 differentiator (vs. a query whose member
 * shares no token with the type, which silently falls through to BM25). {@code unusedThing()} is the
 * indexed-but-UNCOVERED method (T008 empty-ok case): no test calls or names it.
 */
public class FooService {

    public String loadFoo() {
        return "foo";
    }

    public String unusedThing() {
        return "unused";
    }
}
