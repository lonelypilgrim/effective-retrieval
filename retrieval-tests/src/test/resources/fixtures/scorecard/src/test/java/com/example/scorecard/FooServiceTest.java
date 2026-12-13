package com.example.scorecard;

import org.junit.jupiter.api.Test;

/**
 * Feature 121 scorecard fixture — the call-evidence coverage test (T004/T005).
 *
 * <p>{@code shouldLoadFoo} CALLS {@link FooService#loadFoo()}. java-source indexes this test class
 * (via the java.test root in retrieval-profile.yml) so the test's {@code java.method} sibling carries
 * the real {@code calls} edge; the JUnit plugin emits {@code same_method_as} from the
 * {@code test.junit.method} to that sibling. The feature-118 read model follows
 * {@code same_method_as} → {@code calls} to surface call-evidence coverage in BOTH directions.
 */
class FooServiceTest {

    @Test
    void shouldLoadFoo() {
        FooService service = new FooService();
        String result = service.loadFoo();
        org.junit.jupiter.api.Assertions.assertEquals("foo", result);
    }
}
