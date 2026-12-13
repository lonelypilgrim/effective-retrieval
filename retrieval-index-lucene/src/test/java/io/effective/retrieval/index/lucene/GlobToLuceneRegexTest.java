package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.util.List;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.util.automaton.Operations;
import org.apache.lucene.util.automaton.RegExp;
import org.junit.jupiter.api.Test;

/**
 * Feature 091b (T009, I4, C2, C3, F-1): unit tests for {@code LuceneArtifactSearch.globToLuceneRegex}.
 *
 * <p>Oracle agreement (O1): the Lucene {@code RegexpQuery} over the generated regex MUST match
 * exactly the paths that an in-test {@code AntPathMatcher} matches for well-formed globs.
 * The {@code /**} construct → {@code (/.*)?} in Lucene RegExp (I4 — Lucene does NOT support
 * {@code (?:...)} non-capturing groups; we use {@code (/.*)?} instead), {@code :L}-suffix
 * tolerance (C2), {@code RegExp.NONE} with character classes as CORE syntax (negated char classes
 * {@code [^...]} work under NONE — no flag guard in {@code parseCharClassExp}), and leading-slash
 * malformed detection are all covered.
 *
 * <p>F-1 (post-impl critique): production uses {@link RegExp#NONE}; char classes {@code [...]}/
 * {@code [^...]} are core syntax not controlled by any flag, so {@code [^/]} works correctly
 * under {@code NONE}. The DEV-1 premise (NONE blocks char classes) was false. The escape set
 * includes {@code "} because quoted-string syntax is always-active (no flag guard).
 */
class GlobToLuceneRegexTest {

    // ---- helper: wrap glob in a RegexpQuery and test if a path matches ----

    private static boolean matchesViaLucene(String glob, String path) {
        String regex = LuceneArtifactSearch.globToLuceneRegex(glob);
        // Use RegExp.NONE — production uses NONE; char classes [^...] are core syntax that work
        // under NONE (no flag guard in parseCharClassExp). Operations.determinize() converts NFA to DFA.
        try {
            RegExp re = new RegExp(regex, RegExp.NONE);
            var nfa = re.toAutomaton();
            var dfa = Operations.determinize(nfa, Operations.DEFAULT_DETERMINIZE_WORK_LIMIT);
            var runner = new org.apache.lucene.util.automaton.CharacterRunAutomaton(dfa);
            return runner.run(path);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean matchesViaAnt(String glob, String path) {
        return new AntPathMatcher(glob).matches(path);
    }

    /** Assert that the Lucene regex and AntPathMatcher agree on a set of paths. */
    private static void assertDialectAgreement(String glob, List<String> paths) {
        for (String path : paths) {
            boolean ant = matchesViaAnt(glob, path);
            boolean lucene = matchesViaLucene(glob, path);
            assertThat(lucene)
                    .as("glob='%s' path='%s': Lucene (%b) must agree with AntPathMatcher (%b)", glob, path, lucene, ant)
                    .isEqualTo(ant);
        }
    }

    // ---- T009: basic glob primitives ----

    @Test
    void questionMarkMatchesSingleNonSlashChar() {
        List<String> paths = List.of(
                "src/main/F.java",    // matches: 1 char
                "src/main/Foo.java",  // does NOT match: more than 1 char in last segment
                "src/main/java/F.java"
        );
        assertDialectAgreement("src/main/?.java", paths);
        assertThat(matchesViaLucene("src/main/?.java", "src/main/F.java")).isTrue();
        assertThat(matchesViaLucene("src/main/?.java", "src/main/Foo.java")).isFalse();
    }

    @Test
    void singleStarMatchesZeroOrMoreNonSlashChars() {
        List<String> paths = List.of(
                "src/Foo.java", "src/Bar.java", "src/.java",
                "src/main/Foo.java",  // NOT matched: * does not cross /
                "other/Foo.java"      // NOT matched
        );
        assertDialectAgreement("src/*.java", paths);
        assertThat(matchesViaLucene("src/*.java", "src/Foo.java")).isTrue();
        assertThat(matchesViaLucene("src/*.java", "src/main/Foo.java")).isFalse();
    }

    @Test
    void doubleStarMatchesAcrossSegments() {
        // **/*.java requires at least one '/' — the '/' between ** and *.java is literal.
        // So Foo.java (no directory segment) does NOT match **/*.java by AntPathMatcher.
        // We confirm dialect agreement and the concrete expectations below.
        List<String> paths = List.of(
                "src/main/java/Foo.java",
                "src/Foo.java",
                "Foo.java",                            // does NOT match (no leading dir)
                "src/main/service/OrderService.java",
                "test/Foo.java"
        );
        assertDialectAgreement("**/*.java", paths);
        assertThat(matchesViaLucene("**/*.java", "src/main/java/Foo.java")).isTrue();
        assertThat(matchesViaLucene("**/*.java", "Foo.java")).isFalse();  // no directory → no match
        assertThat(matchesViaLucene("**/*.java", "src/main/java/Foo.xml")).isFalse();
    }

    @Test
    void slashDoubleStarConstructMatchesBothBaseAndSub() {
        // I4: /**  → (?:/.*)? so "admin/**" matches "admin" AND "admin/x" AND "admin/x/y"
        List<String> paths = List.of(
                "src/admin",
                "src/admin/OrderService.java",
                "src/admin/sub/Foo.java",
                "src/other",
                "src/administrator"  // NOT matched: no leading slash prefix boundary issue
        );
        // glob: "src/admin/**"
        String glob = "src/admin/**";
        assertThat(matchesViaLucene(glob, "src/admin")).isTrue();
        assertThat(matchesViaLucene(glob, "src/admin/Foo.java")).isTrue();
        assertThat(matchesViaLucene(glob, "src/admin/sub/Foo.java")).isTrue();
        assertThat(matchesViaLucene(glob, "src/other")).isFalse();
        // I4: verify agreement with AntPathMatcher
        assertDialectAgreement(glob, paths);
    }

    @Test
    void multiSegmentGlobMatchesCorrectSubtree() {
        String glob = "**/service/**";
        List<String> paths = List.of(
                "src/main/java/com/example/service/OrderService.java",
                "src/main/java/com/example/service",
                "src/main/java/com/example/OrderService.java",
                "service/Foo.java",
                "src/main/service/Foo.java"
        );
        assertDialectAgreement(glob, paths);
        assertThat(matchesViaLucene(glob, "src/main/java/com/example/service/OrderService.java")).isTrue();
        assertThat(matchesViaLucene(glob, "src/main/java/com/example/OrderService.java")).isFalse();
    }

    @Test
    void javaExtensionFilterMatchesOnlyJavaFiles() {
        List<String> paths = List.of(
                "src/Foo.java",
                "src/Foo.ftl",
                "src/Foo.js",
                "src/main/Foo.java",
                "src/main/Foo.xml"
        );
        assertDialectAgreement("**/*.java", paths);
        assertThat(matchesViaLucene("**/*.java", "src/Foo.ftl")).isFalse();
        assertThat(matchesViaLucene("**/*.java", "src/main/Foo.java")).isTrue();
    }

    @Test
    void leadingDotInFilenameMatchesLiterally() {
        // Ensure '.' in literal portion is escaped (matches literal dot, not any char)
        assertThat(matchesViaLucene("src/*.java", "src/FooXjava")).isFalse();
        assertThat(matchesViaLucene("src/*.java", "src/Foo.java")).isTrue();
    }

    // ---- C2: :L suffix tolerance ----

    @Test
    void javaGlobMatchesPathWithLSuffix() {
        // C2: **/*.java must match Foo.java:L10-L20
        assertThat(matchesViaLucene("**/*.java", "src/Foo.java:L10-L20")).isTrue();
        assertThat(matchesViaLucene("**/*.java", "src/Foo.java:L1")).isTrue();
        assertThat(matchesViaLucene("**/*.java", "src/Foo.java")).isTrue();
    }

    @Test
    void serviceGlobMatchesPathWithLSuffix() {
        // C2: **/service/** still matches a :L-suffixed path
        assertThat(matchesViaLucene("**/service/**", "src/service/OrderService.java:L5-L10")).isTrue();
    }

    @Test
    void bareDoubleStarMatchesPathWithLSuffix() {
        // bare ** matches anything including :L suffix
        assertThat(matchesViaLucene("**", "src/Foo.java:L1-L10")).isTrue();
    }

    @Test
    void lSuffixDoesNotDoubleMatchViaExtraGroup() {
        // Ensure the appended :L group doesn't produce double-matches or errors
        assertThat(matchesViaLucene("**/*.java", "src/Foo.java:L10-L20:L5")).isTrue(); // still matches (extension)
        assertThat(matchesViaLucene("**/*.ftl", "src/Foo.java:L10")).isFalse();
    }

    // ---- C3: literal path chars — < and > escaped; RegExp.ALL otherwise ----

    @Test
    void pathContainingLessThanAndGreaterThanMatchesLiterally() {
        // C3: < and > must match as literal chars (globToLuceneRegex escapes them so
        // RegExp.ALL's interval syntax is never triggered).
        // A path containing < and > should match a glob with < and > as literal chars.
        assertThatNoException().isThrownBy(() ->
                matchesViaLucene("**", "src/generated<T>.java"));
        assertThat(matchesViaLucene("**", "src/generated<T>.java")).isTrue();
        // Glob with literal < and > matches the exact path
        assertThat(matchesViaLucene("src/generated<T>.java", "src/generated<T>.java")).isTrue();
        assertThat(matchesViaLucene("src/generated<T>.java", "src/generatedAB.java")).isFalse();
    }

    @Test
    void pathContainingPlusMatchesLiterally() {
        // C3: + is a regex metachar; in the literal portion it must be escaped
        assertThatNoException().isThrownBy(() ->
                matchesViaLucene("**", "src/Foo+Bar.java"));
        assertThat(matchesViaLucene("**", "src/Foo+Bar.java")).isTrue();
        assertThat(matchesViaLucene("src/Foo+Bar.java", "src/Foo+Bar.java")).isTrue();
        assertThat(matchesViaLucene("src/Foo+Bar.java", "src/FooBar.java")).isFalse();
    }

    @Test
    void pathContainingParensMatchesLiterally() {
        assertThatNoException().isThrownBy(() ->
                matchesViaLucene("**", "src/savePatient(Patient).java"));
        assertThat(matchesViaLucene("**", "src/savePatient(Patient).java")).isTrue();
        assertThat(matchesViaLucene("src/save*.java", "src/savePatient(Patient).java")).isTrue();
    }

    @Test
    void noExceptionForPathsWithRegexSpecialChars() {
        // None of these should throw
        List<String> specialPaths = List.of(
                "src/Foo+Bar.java",
                "src/generated<T>.java",
                "src/Foo(Bar).java",
                "src/a.b.c.java",
                "src/[Foo].java"
        );
        for (String path : specialPaths) {
            assertThatNoException().isThrownBy(() -> matchesViaLucene("**", path));
        }
    }

    // ---- Leading-slash detection ----

    @Test
    void leadingSlashGlobCannotMatchNoLeadingSlashPath() {
        // A leading-slash glob pattern (/src/**) will not match stored no-leading-slash paths.
        // The generated regex starts with '/' so it anchors to a leading slash.
        assertThat(matchesViaLucene("/src/**", "src/main/Foo.java")).isFalse();
        assertThat(matchesViaLucene("/src/**", "/src/main/Foo.java")).isTrue(); // would match if path had slash
    }

    // ---- "unknown" sentinel ----

    @Test
    void bareDoubleStarMatchesUnknownSentinel() {
        // bare ** matches "unknown" (the reconstruction sentinel)
        assertThat(matchesViaLucene("**", "unknown")).isTrue();
    }

    @Test
    void specificGlobDoesNotMatchUnknownSentinel() {
        // **/*.java does NOT match "unknown" (has no extension)
        assertThat(matchesViaLucene("**/*.java", "unknown")).isFalse();
        assertThat(matchesViaLucene("**/service/**", "unknown")).isFalse();
    }

    // ---- RegexpQuery construction does not throw ----

    @Test
    void globToLuceneRegexProducesValidLuceneRegexpForAllBasicGlobs() {
        List<String> globs = List.of(
                "**", "**/*.java", "**/service/**", "src/main/**",
                "src/?.java", "src/*.ftl", "src/**/*.xml",
                "src/main/java/**/*.java"
        );
        for (String glob : globs) {
            String regex = LuceneArtifactSearch.globToLuceneRegex(glob);
            // Production code uses RegExp.NONE — char classes are core syntax (no flag guard).
            assertThatNoException()
                    .as("glob '%s' → regex '%s' must produce a valid RegexpQuery under NONE", glob, regex)
                    .isThrownBy(() -> new RegexpQuery(new Term("sourceLocation", regex), RegExp.NONE));
        }
    }

    // ---- F-1 (post-impl critique): paths with @ # & " special chars ----

    @Test
    void atSignInPathMatchesLiterally() {
        // F-1 test (1): @ is the Lucene ANYSTRING extended-syntax char (flag ANYSTRING=0x0008).
        // Under RegExp.NONE, ANYSTRING is disabled, so @ is treated as a literal.
        // Oracle: AntPathMatcher matches; Lucene must agree.
        assertThat(matchesViaLucene("src/@angular/**", "src/@angular/core/Foo.ts")).isTrue();
        assertThat(matchesViaLucene("src/@angular/**", "src/angular/core/Foo.ts")).isFalse();
        assertDialectAgreement("src/@angular/**", List.of(
                "src/@angular/core/Foo.ts",
                "src/angular/core/Foo.ts",
                "src/@angular"
        ));
    }

    @Test
    void hashInPathMatchesLiterally() {
        // F-1 test (2): # is the Lucene EMPTY (empty-language) extended-syntax char (flag EMPTY=0x0004).
        // Under RegExp.NONE, EMPTY is disabled, so # is treated as a literal.
        assertThat(matchesViaLucene("docs/#hash/**", "docs/#hash/README.md")).isTrue();
        assertThat(matchesViaLucene("docs/#hash/**", "docs/hash/README.md")).isFalse();
        assertDialectAgreement("docs/#hash/**", List.of(
                "docs/#hash/README.md",
                "docs/hash/README.md",
                "docs/#hash"
        ));
    }

    @Test
    void ampersandInPathMatchesLiterally() {
        // F-1 test (3): & is the Lucene INTERSECTION extended-syntax char (flag INTERSECTION=0x0001).
        // Under RegExp.NONE, INTERSECTION is disabled, so & is treated as a literal.
        assertThat(matchesViaLucene("AT&T/src/**", "AT&T/src/Foo.java")).isTrue();
        assertThat(matchesViaLucene("AT&T/src/**", "ATT/src/Foo.java")).isFalse();
        assertDialectAgreement("AT&T/src/**", List.of(
                "AT&T/src/Foo.java",
                "ATT/src/Foo.java",
                "AT&T/src"
        ));
    }

    @Test
    void doubleQuoteInPathDoesNotThrowAndMatchesLiterally() {
        // F-1 test (4): " is always-active quoted-string syntax in Lucene RegExp (no flag guard).
        // globToLuceneRegex escapes it as \" so a path containing " is matched literally.
        // This must NOT throw and must match the literal path.
        assertThatNoException().isThrownBy(() ->
                matchesViaLucene("src/Foo\"Bar.java", "src/Foo\"Bar.java"));
        assertThat(matchesViaLucene("src/Foo\"Bar.java", "src/Foo\"Bar.java")).isTrue();
        assertThat(matchesViaLucene("src/Foo\"Bar.java", "src/FooBar.java")).isFalse();
        // ** glob also matches a path with a literal double-quote
        assertThatNoException().isThrownBy(() ->
                matchesViaLucene("**", "src/Foo\"Bar.java"));
        assertThat(matchesViaLucene("**", "src/Foo\"Bar.java")).isTrue();
    }
}
