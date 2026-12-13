package com.example.scorecard;

import org.junit.jupiter.api.Test;

/**
 * Feature 121 scorecard fixture — the NAMING-ONLY covered test (T007).
 *
 * <p>This BDD-named test resolves to the {@link WidgetService} {@code java.class} by convention
 * (a {@code naming-only} {@code tests} link) but makes NO production call, so {@code getTestCoverage}
 * labels its coverage {@code naming-only} (never call-evidence).
 */
class WidgetServiceTest {

    @Test
    void shouldRenderWidget() {
        // Intentionally no production call: this exercises the naming-only coverage label.
        org.junit.jupiter.api.Assertions.assertTrue(true);
    }
}
