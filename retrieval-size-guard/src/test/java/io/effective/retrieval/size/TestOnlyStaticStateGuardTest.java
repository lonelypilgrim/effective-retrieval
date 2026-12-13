package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 357 (FR-007) — refuses NEW test-only mutable static state in production sources.
 *
 * <p>Three of these accumulated across features 271, 292 and 317 with nothing in the build to notice,
 * and under this repo's class-level test parallelism each was a live cross-class race: one test class
 * writes the global, an unrelated one reads it. That was reproduced, not theorised — a lowered resolve
 * scan cap made a test expecting 40 candidates see 5.
 *
 * <p><strong>Why the predicate is shaped this way.</strong> "Any non-final static" would fail on
 * legitimate production state — caches, one-shot initialisation latches — and a rule that must be
 * suppressed the first time it fires teaches people to suppress it. A rule naming only the three
 * fields feature 357 removed would false-green the next recurrence, which is the entire point of the
 * guard. So the predicate keys on the SHAPE that makes a field test-only: a non-final static whose
 * name says it is for tests, or one written by a {@code set…ForTest(s)} / {@code reset…ForTest(s)}
 * helper. Anything legitimate that trips it goes in {@link #ALLOWLIST} with a reason, so admitting one
 * is a visible decision rather than a silent edit.
 */
class TestOnlyStaticStateGuardTest {

    private static final String ROOT_PROPERTY = "er.reactor.root";

    /** A non-final static field declaration, capturing its name. */
    private static final Pattern STATIC_FIELD = Pattern.compile(
            "^\\s*(?:public\\s+|protected\\s+|private\\s+)?static\\s+(?!final\\b)"
                    + "(?:volatile\\s+)?[\\w.$<>,\\[\\]\\s]+?\\s+(\\w+)\\s*(?:=|;)");

    /**
     * A {@code static final} field whose CONTENTS are mutable — an atomic, or a mutable collection.
     * {@code final} pins the reference, not the state, so such a field is exactly as process-global as
     * a non-final one. The first version of this guard keyed on "static and not final" and therefore
     * MISSED {@code ProjectRootGuard.AUTO_DETECTION_PROBES}, a test-only counter already in the tree —
     * found by the final review, not by the guard that existed to find it.
     */
    private static final Pattern MUTABLE_STATIC_FINAL = Pattern.compile(
            "^\\s*(?:public\\s+|protected\\s+|private\\s+)?static\\s+final\\s+"
                    + "[\\w.]*?(?:AtomicLong|AtomicInteger|AtomicBoolean|AtomicReference|"
                    + "ConcurrentHashMap|HashMap|ArrayList|HashSet|LinkedHashMap|LinkedHashSet)"
                    + "[\\w.$<>,?\\[\\]\\s]*\\s+(\\w+)\\s*=");

    /** The name shape that declares a field's purpose is testing. */
    private static final Pattern TEST_ONLY_NAME = Pattern.compile("(?i).*for_?tests?$");

    /** A helper whose existence marks the field it writes as a test seam. */
    private static final Pattern SEAM_HELPER = Pattern.compile(
            "\\b(?:set|reset)\\w*[Ff]or_?[Tt]ests?\\s*\\(");

    /**
     * A STATIC seam helper. SC-002 forbids the {@code static} modifier on seam methods, not only on
     * seam fields, and the field half alone leaves a hole: a {@code static setXForTest} writing a field
     * in ANOTHER class (or a field whose name does not match) passes the field check while being every
     * bit as process-global. The diff gate found this gap; it is closed here rather than argued away.
     */
    private static final Pattern STATIC_SEAM_METHOD = Pattern.compile(
            "^\\s*(?:public\\s+|protected\\s+|private\\s+)?static\\s+[\\w.$<>,\\[\\]\\s]+?\\s+"
                    + "((?:set|reset)\\w*[Ff]or_?[Tt]ests?)\\s*\\(");

    /**
     * Production statics that are legitimately mutable and NOT test seams. Each entry states why, so a
     * future addition is an argued decision. Keep this list short: it is an escape hatch, and a long
     * one means the predicate is wrong.
     */
    private static final Map<String, String> ALLOWLIST = Map.of(
            "LuceneClassInitBootstrap.executed",
            "one-shot class-init latch: idempotent and order-independent, the opposite of a test seam",
            "LuceneClassInitBootstrap.loadedCount",
            "diagnostic counter for the same one-shot latch; never read by an assertion");

    /**
     * A floor on what the scan must actually see. Without it this guard's happiest failure mode is
     * silence: an empty root list yields an empty offender list yields green, so a wrong reactor root
     * or a changed layout would disable the check while it reported success — the exact false green
     * this feature exists to remove. The number is a floor, not a pin: it must not need editing when a
     * file is added, only when the scan breaks.
     */
    private static final int MINIMUM_FILES_SCANNED = 900;

    @Test
    void productionSourcesCarryNoTestOnlyMutableStatics() {
        List<String> offenders = new ArrayList<>();
        List<Path> roots = mainSourceRoots(reactorRoot());
        int scanned = 0;
        for (Path root : roots) {
            try (Stream<Path> files = Files.walk(root)) {
                List<Path> javaFiles = files.filter(f -> f.toString().endsWith(".java")).toList();
                scanned += javaFiles.size();
                javaFiles.forEach(f -> scan(f, offenders));
            } catch (IOException e) {
                throw new UncheckedIOException("walking " + root, e);
            }
        }
        assertThat(scanned)
                .describedAs("production files scanned by the test-only-static guard. A guard that "
                        + "scans nothing passes everything; this floor makes 'found no offenders' mean "
                        + "'looked and found none' rather than 'did not look'.")
                .isGreaterThanOrEqualTo(MINIMUM_FILES_SCANNED);
        assertThat(offenders)
                .describedAs("test-only mutable static state in production sources. Thread the value "
                        + "through as a parameter or instance field instead: under class-level test "
                        + "parallelism a static seam is readable by every other test class in the JVM, "
                        + "and cleanup cannot close that window. See feature 357.")
                .isEmpty();
    }

    private static void scan(Path file, List<String> offenders) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException("reading " + file, e);
        }
        String className = file.getFileName().toString().replace(".java", "");
        // Deliberately NOT "this file contains a seam helper, so every non-final static in it is a
        // seam" -- that over-matches, banning unrelated legitimate statics in any file that happens to
        // declare one helper (the diff gate found this). A field counts as a seam only when a helper
        // NAMES IT: `setFooForTest` marks `foo`/`fooForTest`, not everything nearby.
        List<String> seamTargets = seamHelperTargets(lines);
        for (String line : lines) {
            if (line.stripLeading().startsWith("*") || line.stripLeading().startsWith("//")) {
                continue; // javadoc and comments describe seams; they are not seams
            }
            Matcher m = STATIC_FIELD.matcher(line);
            Matcher mutableFinal = MUTABLE_STATIC_FINAL.matcher(line);
            String field;
            if (m.find()) {
                field = m.group(1);
            } else if (mutableFinal.find()) {
                field = mutableFinal.group(1);
            } else {
                continue;
            }
            boolean testOnly = TEST_ONLY_NAME.matcher(field).matches()
                    || seamTargets.stream().anyMatch(t -> t.equalsIgnoreCase(field));
            if (!testOnly) {
                continue;
            }
            String key = className + "." + field;
            if (ALLOWLIST.containsKey(key)) {
                continue;
            }
            offenders.add(key + "  (" + file + ")");
        }
        for (String line : lines) {
            if (line.stripLeading().startsWith("*") || line.stripLeading().startsWith("//")) {
                continue;
            }
            Matcher m = STATIC_SEAM_METHOD.matcher(line);
            if (m.find()) {
                offenders.add(className + "." + m.group(1) + "()  STATIC SEAM METHOD  (" + file + ")");
            }
        }
    }

    /**
     * The field names a {@code set…ForTest(s)} / {@code reset…ForTest(s)} helper claims to write, taken
     * from the helper's own name: {@code setCandidateScanCapForTests} claims {@code candidateScanCap}
     * and {@code candidateScanCapForTests}. Name-derived rather than body-derived on purpose — a body
     * parse would be a second, heavier source of truth for a guard whose whole value is being obvious.
     */
    private static List<String> seamHelperTargets(List<String> lines) {
        List<String> targets = new ArrayList<>();
        Pattern named = Pattern.compile("\\b(?:set|reset)(\\w*?)[Ff]or_?[Tt]ests?\\s*\\(");
        for (String line : lines) {
            Matcher m = named.matcher(line);
            while (m.find()) {
                String stem = m.group(1);
                if (stem.isEmpty()) {
                    continue;
                }
                String field = Character.toLowerCase(stem.charAt(0)) + stem.substring(1);
                targets.add(field);
                targets.add(field + "ForTest");
                targets.add(field + "ForTests");
            }
        }
        return targets;
    }

    /**
     * Every {@code src/main/java} under the reactor, at ONE OR TWO levels. One level alone silently
     * skipped {@code samples/sample-enterprise-app} — a declared reactor module with real production
     * sources — because only {@code samples/src/main/java} was probed. A guard that quietly excludes a
     * module is worse than no guard: it reports on a tree that is not the tree. Depth is still bounded
     * rather than a full recursive walk, because git worktrees under {@code .claude/} hold whole
     * checkouts of this repository and walking them would scan every file twice.
     */
    private static List<Path> mainSourceRoots(Path reactorRoot) {
        List<Path> roots = new ArrayList<>();
        try (Stream<Path> modules = Files.list(reactorRoot)) {
            List<Path> candidates = modules
                    .filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted()
                    .toList();
            for (Path module : candidates) {
                Path direct = module.resolve("src/main/java");
                if (Files.isDirectory(direct)) {
                    roots.add(direct);
                }
                try (Stream<Path> nested = Files.list(module)) {
                    nested.filter(Files::isDirectory)
                            .filter(p -> !p.getFileName().toString().startsWith("."))
                            .map(p -> p.resolve("src/main/java"))
                            .filter(Files::isDirectory)
                            .sorted()
                            .forEach(roots::add);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("listing modules under " + reactorRoot, e);
        }
        return roots;
    }

    private static Path reactorRoot() {
        String configured = System.getProperty(ROOT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(Markers.CANNOT_MEASURE
                    + " reactor root unknown: system property '" + ROOT_PROPERTY + "' is unset.");
        }
        return Path.of(configured).normalize();
    }
}
