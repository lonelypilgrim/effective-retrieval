package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 067 — project-configurable JUnit naming convention mapping a test class/method to the
 * production simple name/method it covers. Generic defaults; overridable via
 * {@code pluginSettings["tests-junit"]} keys {@code testClassSuffixes}, {@code testClassPrefixes},
 * {@code testMethodPrefixes}. Malformed settings fall back to defaults.
 */
final class TestNamingConvention {

    private static final List<String> DEFAULT_CLASS_SUFFIXES =
            List.of("Test", "Tests", "IT", "ITCase", "TestCase");
    private static final List<String> DEFAULT_CLASS_PREFIXES = List.of("Test");
    private static final List<String> DEFAULT_METHOD_PREFIXES = List.of("test");

    private final List<String> classSuffixes;
    private final List<String> classPrefixes;
    private final List<String> methodPrefixes;

    private TestNamingConvention(List<String> classSuffixes, List<String> classPrefixes,
            List<String> methodPrefixes) {
        this.classSuffixes = classSuffixes;
        this.classPrefixes = classPrefixes;
        this.methodPrefixes = methodPrefixes;
    }

    static TestNamingConvention fromProfile(ProjectProfile profile) {
        Map<String, Object> settings = section(profile);
        return new TestNamingConvention(
                stringList(settings, "testClassSuffixes", DEFAULT_CLASS_SUFFIXES),
                stringList(settings, "testClassPrefixes", DEFAULT_CLASS_PREFIXES),
                stringList(settings, "testMethodPrefixes", DEFAULT_METHOD_PREFIXES));
    }

    /**
     * The production class simple name, or {@code null} if the test class matches no configured test
     * naming variant (so no {@code tests} link should be attempted).
     */
    String productionClassSimpleName(String testSimpleName) {
        if (testSimpleName == null || testSimpleName.isEmpty()) {
            return null;
        }
        for (String suffix : classSuffixes) {
            if (testSimpleName.length() > suffix.length() && testSimpleName.endsWith(suffix)) {
                return testSimpleName.substring(0, testSimpleName.length() - suffix.length());
            }
        }
        for (String prefix : classPrefixes) {
            if (testSimpleName.length() > prefix.length() && testSimpleName.startsWith(prefix)) {
                return testSimpleName.substring(prefix.length());
            }
        }
        return null;
    }

    /** The production method name: a configured prefix (e.g. {@code test}) stripped, else unchanged. */
    String productionMethodName(String testMethodName) {
        for (String prefix : methodPrefixes) {
            if (testMethodName.length() > prefix.length() && testMethodName.startsWith(prefix)) {
                String rest = testMethodName.substring(prefix.length());
                return Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
            }
        }
        return testMethodName;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(ProjectProfile profile) {
        if (profile == null || profile.pluginSettings() == null) {
            return Map.of();
        }
        Object raw = profile.pluginSettings().get("tests-junit");
        return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private static List<String> stringList(Map<String, Object> settings, String key, List<String> defaults) {
        Object raw = settings.get(key);
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return defaults;
        }
        List<String> values = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
                values.add(text);
            }
        }
        return values.isEmpty() ? defaults : List.copyOf(values);
    }
}
