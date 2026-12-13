package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T020, Constitution I): the candidate rule and the {@code reaches}/{@code exists} code are plugin-agnostic.
 * They read artifact names, qualified names, kinds and the core {@code DefaultWalkPolicy} convention, never a named link
 * type, artifact kind or plugin field. A literal such as {@code "java.method"} in the candidate order would compile and
 * pass every behavioural test on the OpenMRS-shaped fixture; this scan is what notices.
 */
class ClaimsPluginAgnosticGuardTest {

    private static final Path CLAIMS = Path.of("src/main/java/io/effective/retrieval/core/runtime/claims");

    /** The evaluator methods 496 adds or changes, by declaration prefix. */
    static final List<String> EVALUATOR_METHODS = List.of("ClaimResult reaches(", "List<WitnessHop> witnessPath(",
            "ClaimResult exists(", "ClaimResult existsNotFound(", "ClaimResult withNearestCandidates(");

    /** A kind or id prefix ({@code java.method}, {@code db.table:}), a known link type, or a plugin field name. */
    static final Pattern FORBIDDEN = Pattern.compile(
            "^[a-z]+\\.[a-z_]+(:.*)?$"
                    + "|^(calls|writes|reads|declares|tests|extends|implements|imports|references_type|maps_to)$"
                    + "|^(importOnly|defaultWalk|sites|signature|annotations|modifiers)$");

    private static final Pattern STRING_LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** Every string literal in {@code source} that names a plugin vocabulary item, with comments stripped first. */
    static List<String> offenders(String label, String source) {
        String code = source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
        List<String> out = new ArrayList<>();
        Matcher m = STRING_LITERAL.matcher(code);
        while (m.find()) {
            if (FORBIDDEN.matcher(m.group(1)).find()) {
                out.add(label + " names \"" + m.group(1) + "\"");
            }
        }
        if (code.contains(".fields()")) {
            out.add(label + " reads plugin fields");
        }
        return out;
    }

    /** The body of the method declared by {@code prefix}: from its declaration to the first 4-space closing brace. */
    static String method(String source, String prefix) {
        int start = source.indexOf(prefix);
        assertThat(start).as("method %s must exist — if it moved, this guard must move with it", prefix)
                .isNotNegative();
        int end = source.indexOf("\n    }\n", start);
        return source.substring(start, end);
    }

    @Test
    void theCandidateRuleAndTheNewEvaluatorCodeNameNoPluginVocabulary() throws IOException {
        String candidates = Files.readString(CLAIMS.resolve("ClaimCandidates.java"), StandardCharsets.UTF_8);
        String evaluator = Files.readString(CLAIMS.resolve("ClaimEvaluator.java"), StandardCharsets.UTF_8);
        List<String> offenders = new ArrayList<>(offenders("ClaimCandidates", candidates));
        for (String prefix : EVALUATOR_METHODS) {
            offenders.addAll(offenders(prefix, method(evaluator, prefix)));
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void sabotagePlantedVocabularyIsReported() {
        String planted = """
                class X {
                    // "java.method" in a comment is fine
                    int tier(Artifact a) { return "java.method".equals(a.kind()) ? 0 : 1; }
                    boolean skip(Link l) { return "calls".equals(l.type()) || l.fields().get("importOnly") != null; }
                    String fine() { return "resolves to " + "."; }
                }
                """;
        assertThat(offenders("X", planted)).containsExactly(
                "X names \"java.method\"", "X names \"calls\"", "X names \"importOnly\"", "X reads plugin fields");
    }
}
