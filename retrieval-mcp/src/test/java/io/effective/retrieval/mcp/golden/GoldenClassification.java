package io.effective.retrieval.mcp.golden;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 498 US3 (FR-008) — every discovered golden file is classified by the FIRST matching rule of
 * {@code 498/golden-classification.tsv}: {@code current} (validated against its tool's served schema),
 * {@code historical} (a frozen oracle of past output) or {@code excluded} (with a reason).
 *
 * <p><b>Historical is a closed, pinned, evidenced set.</b> A filename reference proves only that a test
 * READS a file, not that the file is an oracle, so a historical row must (1) name a member of the closed
 * {@link #HISTORICAL_FILES} list — adding one is a reviewed code change, not a table edit — (2) pin the
 * file's sha256, which is verified, and (3) cite the assertion that makes it an oracle, as
 * {@code hash|delta <repo-relative path>.java:<line>}. The citation's syntax is checked (the file exists and
 * the line is inside it); its text is re-checked at the diff gate ({@code evidence/historical-oracles.md}).
 */
public final class GoldenClassification {

    public enum Kind { CURRENT, HISTORICAL, EXCLUDED }

    /** {@code none}: the file is the reply. {@code text-field}: the reply is the JSON string in the file's {@code text}. */
    static final Set<String> UNWRAPS = Set.of("none", "text-field");

    public record Rule(int line, String pattern, Kind kind, String tool, String unwrap, String reason,
            String reader, String sha256, String oracle) {
    }

    public record Classified(String file, Rule rule) {
    }

    private static final String CR = "retrieval-core-runtime/src/test/resources/";
    private static final String RT = "retrieval-tests/src/test/resources/";

    /** The closed list. A historical row naming anything else is rejected. */
    public static final Set<String> HISTORICAL_FILES = closedList();

    private static Set<String> closedList() {
        Set<String> s = new java.util.TreeSet<>();
        for (String n : List.of("bare-loadfoo", "change-the-invoice-table", "nonsense-prompt",
                "safely-change-loadfoo", "supplied-seed-loadfoo", "supplied-seed-thin-prompt",
                "understand-how-loadfoo-works", "understand-loadfoo-and-related", "understand-loadfoo",
                "unknown-seed")) {
            s.add(RT + "context/335-pre-change-arity20/" + n + ".json");
        }
        s.add(CR + "packet396-pre-change-capture.json");
        s.add(CR + "packet396-explicit-intent-modify-pre.json");
        for (String n : List.of("blank-4000-spaces", "boundary-exactly-threshold", "boundary-supplementary-plane",
                "fastpath-artifact-id", "shape-callreceiver", "shape-camelcase", "shape-fqn", "shape-javafile",
                "shape-prose", "shape-typename")) {
            s.add(RT + "384/baseline/" + n + ".json");
        }
        for (String n : List.of("cheap-prose-6166", "phase-bm25-prose", "phase-camelcase", "phase-config-property",
                "phase-content-db-table", "phase-exact-name", "phase-exact-qualified", "phase-multi-token",
                "phase-probe-affix-domain-core", "phase-probe-contains", "under-cap-100-tokens")) {
            s.add(RT + "385/baseline/" + n + ".json");
        }
        for (String n : List.of("pole-200-chars-auto", "pole-200-chars-verbatim", "pole-multiword-auto",
                "pole-multiword-verbatim", "pole-typename-auto", "pole-typename-verbatim")) {
            s.add(RT + "386/baseline/" + n + ".json");
        }
        for (String n : List.of("allowed-kinds", "astral-1000", "at-384-threshold-1000", "at-smallest-candidate-2000",
                "excluded-kinds", "explicit-intent-modify", "just-over-384-threshold-1001", "max-artifacts-1",
                "no-match-1000", "resolvable-seed", "short-two-chars", "source-snippets-on", "tiny-50",
                "unresolvable-seed")) {
            s.add(CR + "498/pre498-packet-prompt/" + n + ".json");
        }
        return java.util.Collections.unmodifiableSet(s);
    }

    private static final Pattern ORACLE = Pattern.compile("(hash|delta) (\\S+\\.java):(\\d+)");

    private final List<Rule> rules;
    private final List<PathMatcher> matchers = new ArrayList<>();

    private GoldenClassification(List<Rule> rules) {
        this.rules = List.copyOf(rules);
        for (Rule r : rules) {
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + r.pattern()));
        }
    }

    public List<Rule> rules() {
        return rules;
    }

    public static GoldenClassification parse(List<String> tsvLines) {
        List<Rule> rules = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (String raw : tsvLines) {
            n++;
            if (raw.isBlank() || raw.startsWith("#")) {
                continue;
            }
            String[] f = raw.split("\t", -1);
            if (f.length != 8) {
                throw new IllegalArgumentException("line " + n + ": expected 8 columns, got " + f.length);
            }
            if (!seen.add(f[0])) {
                throw new IllegalArgumentException("line " + n + ": duplicate rule `" + f[0] + "`");
            }
            Kind kind = Kind.valueOf(f[1].toUpperCase(java.util.Locale.ROOT));
            Rule r = new Rule(n, f[0], kind, f[2], f[3], f[4], f[5], f[6], f[7]);
            if (kind != Kind.EXCLUDED && r.tool().isBlank()) {
                throw new IllegalArgumentException("line " + n + ": a " + kind + " rule needs a tool");
            }
            if (kind != Kind.CURRENT && r.reason().isBlank()) {
                throw new IllegalArgumentException("line " + n + ": a " + kind + " rule needs a reason");
            }
            // Every accepted value is implemented in StoredGoldenConformanceTest.unwrap. An accepted
            // value with no implementation would validate the wrapper, not the reply (498 fold: the
            // former `packet396-arm` was accepted here and implemented nowhere).
            if (!UNWRAPS.contains(r.unwrap())) {
                throw new IllegalArgumentException("line " + n + ": unknown unwrap `" + r.unwrap() + "`");
            }
            rules.add(r);
        }
        return new GoldenClassification(rules);
    }

    public static GoldenClassification load(Path tsv) {
        try {
            return parse(Files.readAllLines(tsv, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** First-match classification of every file; any file matching no rule is an error, named. */
    public List<Classified> classify(List<String> files) {
        List<Classified> out = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        for (String f : files) {
            Rule hit = null;
            for (int i = 0; i < rules.size() && hit == null; i++) {
                if (matchers.get(i).matches(Path.of(f))) {
                    hit = rules.get(i);
                }
            }
            if (hit == null) {
                unmatched.add(f);
            } else {
                out.add(new Classified(f, hit));
            }
        }
        if (!unmatched.isEmpty()) {
            throw new IllegalStateException("unclassified golden files: " + unmatched);
        }
        return out;
    }

    /**
     * The historical checks over a classification: membership, pinned hash, citation syntax, and that the
     * historical set equals the closed list exactly. Returns the problems; empty means sound.
     */
    public static List<String> historicalProblems(Path repo, List<Classified> classified) {
        List<String> problems = new ArrayList<>();
        Set<String> historical = new java.util.TreeSet<>();
        for (Classified c : classified) {
            if (c.rule().kind() != Kind.HISTORICAL) {
                continue;
            }
            historical.add(c.file());
            if (!HISTORICAL_FILES.contains(c.file())) {
                problems.add(c.file() + ": classified historical but not in the closed HISTORICAL_FILES list");
                continue;
            }
            String actual = sha256(repo.resolve(c.file()));
            if (!actual.equals(c.rule().sha256())) {
                problems.add(c.file() + ": pinned sha256 " + c.rule().sha256() + " but the file hashes to " + actual);
            }
            Matcher m = ORACLE.matcher(c.rule().oracle());
            if (!m.matches()) {
                problems.add(c.file() + ": no `hash|delta <path>.java:<line>` oracle citation");
                continue;
            }
            Path cited = repo.resolve(m.group(2));
            if (!Files.isRegularFile(cited)) {
                problems.add(c.file() + ": oracle cites a missing file " + m.group(2));
                continue;
            }
            try {
                int lines = Files.readAllLines(cited, StandardCharsets.UTF_8).size();
                int at = Integer.parseInt(m.group(3));
                if (at < 1 || at > lines) {
                    problems.add(c.file() + ": oracle line " + at + " is outside " + m.group(2) + " (" + lines + ")");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        Set<String> missing = new java.util.TreeSet<>(HISTORICAL_FILES);
        missing.removeAll(historical);
        if (!missing.isEmpty()) {
            problems.add("closed-list members not classified historical: " + missing);
        }
        return problems;
    }

    /** Per-rule hit counts, for the census. */
    public static Map<String, Integer> counts(List<Classified> classified) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Classified c : classified) {
            out.merge(c.rule().kind().name().toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
        }
        return out;
    }

    public static String sha256(Path file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
