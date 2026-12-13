package io.effective.retrieval.plugin.ofbiz.testdef;

import java.util.List;

/**
 * Feature 259 lane (b) — a minimal, plugin-local test-class → production-class naming convention. Kept
 * local (not shared with tests-junit) to preserve module decoupling: the testdef plugin must not depend
 * on the tests-junit plugin. Defaults mirror the JUnit convention's class suffixes/prefixes so a testdef
 * suite class like {@code DelegatorUnitTests} resolves to {@code Delegator}.
 */
final class TestdefNamingConvention {

    private static final List<String> CLASS_SUFFIXES =
            List.of("IntegrationTests", "UnitTests", "TestCase", "ITCase", "Tests", "Test", "IT");
    private static final List<String> CLASS_PREFIXES = List.of("Test");

    private TestdefNamingConvention() {
    }

    /**
     * The production class simple name for a test class simple name, or {@code null} when the test class
     * matches no configured naming variant (so no {@code tests} link is attempted).
     */
    static String productionClassSimpleName(String testSimpleName) {
        if (testSimpleName == null || testSimpleName.isEmpty()) {
            return null;
        }
        for (String suffix : CLASS_SUFFIXES) {
            if (testSimpleName.length() > suffix.length() && testSimpleName.endsWith(suffix)) {
                return testSimpleName.substring(0, testSimpleName.length() - suffix.length());
            }
        }
        for (String prefix : CLASS_PREFIXES) {
            if (testSimpleName.length() > prefix.length() && testSimpleName.startsWith(prefix)) {
                return testSimpleName.substring(prefix.length());
            }
        }
        return null;
    }

    static String simpleName(String fqn) {
        if (fqn == null) {
            return "";
        }
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }
}
