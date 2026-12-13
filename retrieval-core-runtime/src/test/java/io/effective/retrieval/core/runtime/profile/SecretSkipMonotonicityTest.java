package io.effective.retrieval.core.runtime.profile;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Feature 467 (TQ-002): the new secret-skip only narrows what it excludes. Over 20,000 seeded paths,
 * every path the new predicate excludes is excluded by the pre-467 predicate (copied below as the
 * oracle), except a project-root or {@code \}-separated {@code .env*} path (spec: Monotonic).
 *
 * <p>Plan D6: a subset check alone is GREEN on the unchanged tree, where new == old. The anchor
 * (at least 1,000 paths the old predicate excludes and the new one admits) makes the test bite, and the
 * {@code .env} floor proves the generator reaches the exception it allows.
 */
class SecretSkipMonotonicityTest {

    private static final int PATHS = 20_000;

    private static final String[] SEGMENTS = {
        "src", "main", "java", "secret", "Secret", "SECRETS", "config", ".env", ".envrc", "app", "auth", "x"};

    private static final String[] NAMES = {
        "Holder", "SharedConsumerSecret", "secret", "secrets", "client_secret", ".secret",
        "application-secret", "deploy"};

    /** The 20 code extensions, then the non-code ones; {@code null} is "no extension". */
    private static final String[] EXTENSIONS = {
        "java", "kt", "kts", "groovy", "scala", "js", "mjs", "cjs", "jsx", "ts", "tsx",
        "ftl", "ftlh", "ftlx", "jsp", "jspx", "jspf", "tag", "tagx", "vm",
        "properties", "xml", "yml", "json", "bak", "key", "pem", "local", null};

    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    @Test
    void newPredicateExcludesOnlyWhatTheOldOneDidExceptEnvPaths() {
        Random random = new Random(467);
        List<String> notMonotonic = new ArrayList<>();
        int newlyAdmitted = 0;
        int envException = 0;
        for (int i = 0; i < PATHS; i++) {
            String raw = generate(random);
            boolean now = loader.shouldExclude(raw);
            boolean before = oldShouldExclude(raw);
            if (now && !before) {
                if (isEnvException(raw)) {
                    envException++;
                } else {
                    notMonotonic.add(raw);
                }
            }
            if (before && !now) {
                newlyAdmitted++;
            }
        }

        assertThat(notMonotonic)
                .as("paths the new predicate excludes that the old one admitted (outside the .env exception)")
                .isEmpty();
        assertThat(newlyAdmitted)
                .as("paths the old predicate excluded and the new one admits (plan D6 anchor)")
                .isGreaterThanOrEqualTo(1_000);
        assertThat(envException)
                .as("generated paths under the root or backslash .env exception")
                .isGreaterThanOrEqualTo(50);
    }

    /** The pre-467 predicate, verbatim apart from the explicit locale. */
    private static boolean oldShouldExclude(String path) {
        String normalized = path == null ? "" : path.toLowerCase(Locale.ROOT);
        return normalized.contains("secret")
                || normalized.endsWith(".key")
                || normalized.endsWith(".pem")
                || normalized.contains("/.env");
    }

    /** A root or {@code \}-separated {@code .env*} path: the spec's only allowed new exclusions. */
    private static boolean isEnvException(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        String normalized = lower.replace('\\', '/');
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return ("/" + normalized).contains("/.env") && !lower.contains("/.env");
    }

    private static String generate(Random random) {
        String separator = random.nextInt(10) == 0 ? "\\" : "/";
        int directories = random.nextInt(5);
        StringBuilder path = new StringBuilder();
        for (int d = 0; d < directories; d++) {
            path.append(SEGMENTS[random.nextInt(SEGMENTS.length)]).append(separator);
        }
        String extension = EXTENSIONS[random.nextInt(EXTENSIONS.length)];
        path.append(NAMES[random.nextInt(NAMES.length)]);
        if (extension != null) {
            path.append('.').append(extension);
        } else if (random.nextInt(5) == 0) {
            // Directory-like: a trailing separator only where the name has no extension (plan r1).
            path.append(separator);
        }
        return path.toString();
    }
}
