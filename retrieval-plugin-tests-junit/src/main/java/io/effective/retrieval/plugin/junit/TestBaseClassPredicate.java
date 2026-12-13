package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Feature 259 lane (a) — the CONSERVATIVE predicate that decides whether a class is a recognized
 * JUnit test base / test class by its simple name suffix. A class is a candidate test-base only when
 * its simple name ends with one of the configured suffixes (default
 * {@code TestCase / UnitTests / IntegrationTests / Tests / Test}). The suffix match is NEVER sufficient
 * on its own — {@link JUnitTestArtifactExtractor} additionally requires the class to live in a test
 * source root AND to have (local or inherited) recognized test methods, so a production
 * {@code *TestCase} in {@code src/main} with no test methods is rejected (FR-001a / TQ-004).
 *
 * <p>Configurable via {@code pluginSettings["tests-junit"].testBaseSuffixes}; malformed settings fall
 * back to the defaults. The suffix set is checked LONGEST-first so {@code IntegrationTests} wins over
 * {@code Tests}/{@code Test}.
 */
final class TestBaseClassPredicate {

    static final List<String> DEFAULT_TEST_BASE_SUFFIXES =
            List.of("IntegrationTests", "UnitTests", "TestCase", "Tests", "Test");

    private final List<String> suffixes;

    private TestBaseClassPredicate(List<String> suffixes) {
        this.suffixes = suffixes;
    }

    static TestBaseClassPredicate fromProfile(ProjectProfile profile) {
        return new TestBaseClassPredicate(resolveSuffixes(profile));
    }

    /**
     * True when {@code simpleName} ends with a configured test-base suffix (the NAME gate only — the
     * caller still requires a test source root and recognized test methods before minting).
     */
    boolean nameMatchesTestBase(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) {
            return false;
        }
        for (String suffix : suffixes) {
            if (simpleName.length() > suffix.length() && simpleName.endsWith(suffix)) {
                return true;
            }
            if (simpleName.equals(suffix)) {
                return true;
            }
        }
        return false;
    }

    List<String> suffixes() {
        return suffixes;
    }

    @SuppressWarnings("unchecked")
    private static List<String> resolveSuffixes(ProjectProfile profile) {
        if (profile == null || profile.pluginSettings() == null) {
            return DEFAULT_TEST_BASE_SUFFIXES;
        }
        Object raw = profile.pluginSettings().get("tests-junit");
        if (!(raw instanceof Map<?, ?> map)) {
            return DEFAULT_TEST_BASE_SUFFIXES;
        }
        Object suffixesRaw = ((Map<String, Object>) map).get("testBaseSuffixes");
        if (!(suffixesRaw instanceof List<?> list) || list.isEmpty()) {
            return DEFAULT_TEST_BASE_SUFFIXES;
        }
        List<String> values = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
                values.add(text);
            }
        }
        if (values.isEmpty()) {
            return DEFAULT_TEST_BASE_SUFFIXES;
        }
        // Longest-first so IntegrationTests wins over Tests/Test.
        values.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return List.copyOf(values);
    }

    static String simpleName(String fqn) {
        if (fqn == null) {
            return "";
        }
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }

    static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
