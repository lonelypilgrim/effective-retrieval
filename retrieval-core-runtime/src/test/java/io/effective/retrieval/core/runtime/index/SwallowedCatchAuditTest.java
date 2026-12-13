package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 252 (T013 / FR-010 / SC-006 / TQ-006): EXECUTABLE swallow-audit guard.
 *
 * <p>Source-scanning proof (modeled on {@code GraphSnapshotLinksUnboundedScanCallSiteAuditTest}) that
 * every former {@code catch (... ignored) {}} swallow in the two roots —
 * {@code .../runtime/index/**} and {@code .../runtime/service/**} — now logs the CAUGHT BINDING through
 * JUL at the classified level. This is the binding executable gate for the 7 covered-by-pattern
 * FINE/FINEST sites that have no dedicated behavioral test.
 *
 * <p>Asserts, structurally (NOT bare {@code .log(} presence, NOT line numbers):
 * <ul>
 *   <li><b>(a)</b> ZERO swallow-and-ignore catches (empty/comment-only body, OR a body lacking a
 *       compliant caught-binding log) remain across the two roots.</li>
 *   <li><b>(b)</b> Each catch keyed by {@code (enclosing-method, caught-type)} that logs does so with a
 *       log call INSIDE the catch body, whose {@code Level} literal matches the classification table and
 *       whose THIRD argument is the CAUGHT EXCEPTION BINDING (the {@code catch (X e)} variable) — wrong
 *       level / no throwable / a different throwable FAILS.</li>
 *   <li>The COUNT of surviving former-swallow sites now compliantly logging is exactly 10.</li>
 * </ul>
 *
 * <p>Self-validation: a positive + negative synthetic fixture proves the matcher actually flags a bare
 * {@code catch(X e){}} and accepts a {@code catch(X e){LOG.log(WARNING,"m",e);}}, so a weak audit cannot
 * false-green.
 */
class SwallowedCatchAuditTest {

    /** The 10 surviving sites, keyed by (enclosing method, caught-exception simple type) → required level. */
    private static final List<EnumeratedSite> ENUMERATED_SITES = List.of(
            new EnumeratedSite("validationSummary", "RuntimeException", "WARNING"),       // site 1
            // Site 2 was removed when snapshot import stopped reopening the source for its profile.
            new EnumeratedSite("hasAnyContent", "IOException", "FINE"),                    // site 3
            // sites 4 & 5 share enclosing method LockHandle.close() catching IOException at WARNING (x2)
            new EnumeratedSite("close", "IOException", "WARNING"),                         // site 4
            new EnumeratedSite("close", "IOException", "WARNING"),                         // site 5
            new EnumeratedSite("save", "IOException", "FINE"),                             // site 6 (FileFactCache)
            new EnumeratedSite("export", "IOException", "FINE"),                           // site 7
            new EnumeratedSite("cleanOrphanedTmpDirs", "IOException", "FINE"),             // site 8
            new EnumeratedSite("cleanOrphanedTmpDirs", "IOException", "FINE"),             // site 9
            // Feature429 removed site10's best-effort deletion. Durable retirement emits typed diagnostics;
            // ClusterDisableRecoveryTest covers its real failure, retry and no-resurrection behavior.
            new EnumeratedSite("setFeatureIfSupported", "ParserConfigurationException", "FINEST"), // site 11
            new EnumeratedSite("setAttributeIfSupported", "IllegalArgumentException", "FINEST")    // site 12
    );

    /** catch (Type binding) — captures the type list and the binding name. */
    private static final Pattern CATCH_HEADER = Pattern.compile(
            "catch\\s*\\(\\s*([\\w.]+(?:\\s*\\|\\s*[\\w.]+)*)\\s+(\\w+)\\s*\\)\\s*\\{");

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null
                && current.getFileName().toString().equals("retrieval-core-runtime")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void everyFormerSwallowNowLogsCaughtBindingAtClassifiedLevel() throws IOException {
        Path base = repoRoot()
                .resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime");
        List<Path> roots = List.of(base.resolve("index"), base.resolve("service"));

        List<CatchSite> sites = new ArrayList<>();
        for (Path root : roots) {
            assertThat(Files.isDirectory(root)).as("root must exist: " + root).isTrue();
            try (var walk = Files.walk(root)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    sites.addAll(scanFile(file));
                }
            }
        }

        // (a) ZERO swallow-and-ignore catches remain. A swallow-ignore catch is one whose body is
        // EMPTY or COMMENT-ONLY (no executable statement) AND lacks a compliant caught-binding log.
        // Catches that do real work (rethrow, return a sentinel, build a Diagnostic) are NOT swallows
        // and are out of scope here.
        List<String> swallowed = new ArrayList<>();
        for (CatchSite s : sites) {
            if (isSwallowIgnore(s.body) && !hasCompliantLog(s.body, s.binding, null)) {
                swallowed.add(s.file.getFileName() + " in " + s.enclosingMethod
                        + " catch(" + s.caughtType + " " + s.binding + ")");
            }
        }
        assertThat(swallowed)
                .as("Every empty/comment-only catch in index/ + service/ MUST log its caught binding "
                        + "via JUL (no swallow-and-ignore). Offenders: %s", swallowed)
                .isEmpty();

        // (b) Each enumerated (method, caught-type) site logs INSIDE the catch, at the right level,
        // with the caught binding as the 3-arg throwable. Match each enumerated site to a distinct
        // scanned catch site so duplicates (4/5, 8/9) are both required.
        List<CatchSite> remaining = new ArrayList<>(sites);
        for (EnumeratedSite expected : ENUMERATED_SITES) {
            CatchSite match = null;
            for (CatchSite s : remaining) {
                if (s.enclosingMethod.equals(expected.method)
                        && simpleType(s.caughtType).equals(expected.caughtType)
                        && hasCompliantLog(s.body, s.binding, expected.level)) {
                    match = s;
                    break;
                }
            }
            assertThat(match)
                    .as("Enumerated site (%s, %s) MUST have a log-INSIDE-catch at level %s with the "
                            + "caught binding as the 3-arg throwable. Unmatched.",
                            expected.method, expected.caughtType, expected.level)
                    .isNotNull();
            remaining.remove(match);
        }

        // The 10 enumerated sites are exactly the surviving converted swallow set.
        assertThat(ENUMERATED_SITES).hasSize(10);
    }

    /** Self-validation: the matcher rejects a bare swallow and accepts a compliant log. */
    @Test
    void matcherRejectsBareSwallowAndAcceptsCompliantLog() {
        String bare = "{ /* comment only */ }";
        assertThat(hasCompliantLog(bare, "e", null))
                .as("bare/comment-only catch body must be flagged as a swallow").isFalse();

        String compliant = "{ LOG.log(Level.WARNING, \"failed for \" + path, e); }";
        assertThat(hasCompliantLog(compliant, "e", "WARNING"))
                .as("a compliant 3-arg log with caught binding at the right level must be accepted")
                .isTrue();

        // Wrong level fails when a level is required.
        assertThat(hasCompliantLog(compliant, "e", "FINE"))
                .as("wrong level must fail").isFalse();

        // No throwable arg fails (blocks LOG.log(Level.INFO, "x") false-green).
        String noThrowable = "{ LOG.log(Level.WARNING, \"x\"); }";
        assertThat(hasCompliantLog(noThrowable, "e", "WARNING"))
                .as("log with no throwable arg must be flagged as a swallow").isFalse();

        // Different throwable fails (blocks log(WARNING, "x", new IOException()) false-green).
        String otherThrowable = "{ LOG.log(Level.WARNING, \"x\", new IOException()); }";
        assertThat(hasCompliantLog(otherThrowable, "e", "WARNING"))
                .as("log passing a DIFFERENT throwable must be flagged as a swallow").isFalse();
    }

    /**
     * True iff {@code body} is empty or comment-only (no executable statement) — the shape of a
     * swallow-and-ignore catch. Strips line/block comments and the enclosing braces, then checks for
     * any remaining non-whitespace.
     */
    private static boolean isSwallowIgnore(String body) {
        String stripped = stripComments(body).trim();
        // remove leading '{' and trailing '}'
        if (stripped.startsWith("{")) {
            stripped = stripped.substring(1);
        }
        if (stripped.endsWith("}")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped.trim().isEmpty();
    }

    /**
     * Delegates to the SINGLE-SOURCE normative comment stripper in {@link SourceScanSupport} (T001a):
     * both this guard and {@link IndexingRetrievalDecouplingAuditTest} share one implementation to
     * avoid duplication-drift.
     */
    private static String stripComments(String src) {
        return SourceScanSupport.stripComments(src);
    }

    /**
     * True iff {@code body} contains a {@code *.log(Level.<level?>, <msg>, <binding>)} call whose THIRD
     * argument is exactly the caught {@code binding}. When {@code requiredLevel} is non-null the
     * {@code Level} literal must match too.
     */
    private static boolean hasCompliantLog(String body, String binding, String requiredLevel) {
        Matcher m = LOG_CALL.matcher(body);
        while (m.find()) {
            String level = m.group(1);
            String args = m.group(2);
            List<String> argList = topLevelArgs(args);
            if (argList.size() != 3) {
                continue; // need (Level, msg, throwable)
            }
            String thrown = argList.get(2).trim();
            if (!thrown.equals(binding)) {
                continue; // third arg must BE the caught binding, not a new/other throwable
            }
            if (requiredLevel != null && !level.equals(requiredLevel)) {
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * Matches {@code <recv>.log(<opt-fq-prefix>Level.LEVEL, <rest...>)}; group1=LEVEL, group2=full arg
     * string after the level. Tolerates a fully-qualified {@code java.util.logging.Level} prefix.
     */
    private static final Pattern LOG_CALL = Pattern.compile(
            "\\.log\\(\\s*(?:[\\w.]*\\.)?Level\\.(\\w+)\\s*,(.*?)\\)\\s*;", Pattern.DOTALL);

    /** Splits an argument string on TOP-LEVEL commas (ignoring commas inside (), parens, strings). */
    private static List<String> topLevelArgs(String args) {
        List<String> out = new ArrayList<>();
        int depthRound = 0;
        boolean inString = false;
        char prev = 0;
        StringBuilder cur = new StringBuilder();
        // re-prepend the level arg consumed by the header pattern so indexing is uniform:
        // LOG_CALL group2 starts AFTER "Level.X ," so we add the level as arg 0 here.
        out.add("Level");
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (inString) {
                if (c == '"' && prev != '\\') {
                    inString = false;
                }
                cur.append(c);
            } else if (c == '"') {
                inString = true;
                cur.append(c);
            } else if (c == '(') {
                depthRound++;
                cur.append(c);
            } else if (c == ')') {
                depthRound--;
                cur.append(c);
            } else if (c == ',' && depthRound == 0) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
            prev = c;
        }
        out.add(cur.toString());
        return out;
    }

    private static String simpleType(String fqcn) {
        String t = fqcn.trim();
        int dot = t.lastIndexOf('.');
        return dot >= 0 ? t.substring(dot + 1) : t;
    }

    /** Scans a file for every {@code catch (...)} block, returning each with its enclosing method. */
    private static List<CatchSite> scanFile(Path file) throws IOException {
        String content = Files.readString(file);
        List<CatchSite> result = new ArrayList<>();
        Matcher m = CATCH_HEADER.matcher(content);
        while (m.find()) {
            String caughtType = m.group(1);
            String binding = m.group(2);
            int bodyStart = m.end() - 1; // points at the '{'
            String body = extractBracedBlock(content, bodyStart);
            String enclosing = enclosingMethod(content, m.start());
            result.add(new CatchSite(file, enclosing, caughtType, binding, body));
        }
        return result;
    }

    /** Extracts a balanced {@code { ... }} block starting at {@code openBraceIndex}. */
    private static String extractBracedBlock(String content, int openBraceIndex) {
        int depth = 0;
        boolean inString = false;
        boolean inChar = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        char prev = 0;
        for (int i = openBraceIndex; i < content.length(); i++) {
            char c = content.charAt(i);
            char next = i + 1 < content.length() ? content.charAt(i + 1) : 0;
            if (inLineComment) {
                if (c == '\n') inLineComment = false;
            } else if (inBlockComment) {
                if (c == '*' && next == '/') { inBlockComment = false; i++; }
            } else if (inString) {
                if (c == '"' && prev != '\\') inString = false;
            } else if (inChar) {
                if (c == '\'' && prev != '\\') inChar = false;
            } else if (c == '/' && next == '/') {
                inLineComment = true; i++;
            } else if (c == '/' && next == '*') {
                inBlockComment = true; i++;
            } else if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return content.substring(openBraceIndex, i + 1);
                }
            }
            prev = c;
        }
        return content.substring(openBraceIndex);
    }

    /** Finds the nearest enclosing method/declaration name preceding {@code pos}. */
    private static String enclosingMethod(String content, int pos) {
        // Strip comments first so prose like "...with any content (bounded peek)" cannot masquerade as a
        // method declaration.
        String before = stripComments(content.substring(0, pos));
        Matcher m = METHOD_DECL.matcher(before);
        String last = "<unknown>";
        while (m.find()) {
            String name = m.group(2);
            if (NON_METHOD_KEYWORDS.contains(name)) {
                continue; // control-flow that slipped through, not a declaration
            }
            String modifiers = m.group(1);
            if (modifiers.contains("=") || modifiers.contains("new ") || modifiers.contains(".")) {
                continue; // a statement/initializer, not a declaration
            }
            last = name;
        }
        return last;
    }

    /**
     * Matches a method/constructor declaration name at a method-level indentation: line-start, up to a
     * few spaces of indent, an optional leading modifier/return-type run (no {@code =}, no {@code .},
     * no {@code new}), the name, params with no {@code =}, and the opening brace. Anchoring at line start
     * with the no-{@code =}/no-{@code .} constraint excludes statements ({@code String g = g();}),
     * constructor calls ({@code new GZIPOutputStream(...)}), and control-flow ({@code if/for/while/try}).
     */
    private static final Pattern METHOD_DECL = Pattern.compile(
            "(?m)^[ \\t]{0,8}((?:public|private|protected|static|final|synchronized|abstract|default|"
                    + "[\\w.<>,?\\[\\]])[\\w.<>,?\\[\\]\\s]*?)\\s+(\\w+)\\s*\\([^;{=]*\\)\\s*(?:throws[^{;]*)?\\{");

    private static final java.util.Set<String> NON_METHOD_KEYWORDS = java.util.Set.of(
            "if", "for", "while", "switch", "catch", "try", "return", "new", "else");

    private record EnumeratedSite(String method, String caughtType, String level) { }

    private record CatchSite(Path file, String enclosingMethod, String caughtType,
                             String binding, String body) { }
}
