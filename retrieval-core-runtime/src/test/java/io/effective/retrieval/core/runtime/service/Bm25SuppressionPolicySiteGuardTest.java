package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 472 (FR-005, plan D6): every production site that applies {@link Bm25SuppressionPolicy} gives it
 * access to row texts, so all sites agree on what is supported. A lookup-less policy in main code would
 * silently fall back to name-only support at that one site.
 */
class Bm25SuppressionPolicySiteGuardTest {

    private static final String POLICY = "(?:[\\w.]+\\.)?Bm25SuppressionPolicy";
    private static final Pattern NO_ARG = Pattern.compile("new\\s+" + POLICY + "\\s*\\(\\s*\\)");
    private static final Pattern NONE = Pattern.compile("LiteralTextLookup\\s*\\.\\s*NONE");
    private static final Pattern ANY_CONSTRUCTION = Pattern.compile("new\\s+" + POLICY + "\\s*\\(");
    /** Diff gate r1: a method reference builds a policy no {@code new} expression shows. */
    private static final Pattern CONSTRUCTOR_REFERENCE = Pattern.compile("Bm25SuppressionPolicy\\s*::\\s*new");
    /** The only lookups a main site may pass: the service's literal read, or the parameter carrying it. */
    private static final Pattern REVIEWED_ARGUMENT = Pattern.compile(
            "new\\s+" + POLICY + "\\s*\\(\\s*(?:callbacks::literalTexts|textLookup)\\s*\\)");
    private static final Pattern SEED_SUPPRESSION_CALL = Pattern.compile("applySeedSuppression\\s*\\(");
    private static final String POLICY_FILE = "Bm25SuppressionPolicy.java";

    /** The four reviewed sites (spec Edge Cases): main, graph seed, path-excluded probe, assemble seed. */
    private static final int REVIEWED_SITES = 4;

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("retrieval-core-runtime").resolve("pom.xml"))) {
            dir = dir.getParent();
        }
        assertThat(dir).as("repository root above %s", Path.of("").toAbsolutePath()).isNotNull();
        return dir;
    }

    /** Every {@code src/main/java} tree up to two module levels deep, skipping hidden dirs and build output. */
    private static List<Path> mainSources() {
        Path root = repoRoot();
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> dirs = Files.walk(root, 5)) {
            List<Path> mainRoots = dirs.filter(Files::isDirectory)
                    .filter(d -> d.endsWith(Path.of("src", "main", "java")))
                    .filter(d -> {
                        for (Path segment : root.relativize(d)) {
                            String name = segment.toString();
                            if (name.startsWith(".") || name.equals("target")) {
                                return false;
                            }
                        }
                        return true;
                    })
                    .toList();
            for (Path main : mainRoots) {
                try (Stream<Path> files = Files.walk(main)) {
                    files.filter(f -> f.toString().endsWith(".java")).forEach(sources::add);
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return sources;
    }

    private static List<String> hits(Pattern pattern, boolean excludePolicy) {
        List<String> found = new ArrayList<>();
        for (Path file : mainSources()) {
            if (excludePolicy && file.getFileName().toString().equals(POLICY_FILE)) {
                continue;
            }
            String text;
            try {
                text = Files.readString(file);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                found.add(file.getFileName() + ":" + (text.substring(0, matcher.start()).split("\n", -1).length));
            }
        }
        return found;
    }

    @Test
    void theScanSeesTheCoreRuntimeSources() {
        // Non-vacuity: the walk must reach the module that holds the four sites.
        assertThat(mainSources()).anySatisfy(p ->
                assertThat(p.getFileName().toString()).isEqualTo("AgentSearchReadModel.java"));
        assertThat(mainSources()).anySatisfy(p ->
                assertThat(p.getFileName().toString()).isEqualTo("RetrievalService.java"));
    }

    @Test
    void noMainSourceConstructsALookupLessPolicy() {
        assertThat(hits(NO_ARG, true)).isEmpty();
    }

    @Test
    void noMainSourcePassesTheEmptyLookup() {
        assertThat(hits(NONE, true)).isEmpty();
    }

    @Test
    void exactlyTheFourReviewedSitesConstructAPolicy() {
        // A fifth construction is a new site: review it, then raise this count.
        assertThat(hits(ANY_CONSTRUCTION, true)).hasSize(REVIEWED_SITES);
    }

    @Test
    void everyConstructionPassesTheReviewedLookup() {
        // A lambda such as ids -> Map.of() would compile and silently restore name-only support.
        assertThat(hits(REVIEWED_ARGUMENT, true)).hasSize(REVIEWED_SITES);
    }

    @Test
    void noMainSourceBuildsAPolicyByConstructorReference() {
        assertThat(hits(CONSTRUCTOR_REFERENCE, true)).isEmpty();
    }

    @Test
    void theSeedSuppressionHelperHasOneCallerWhichPassesTheServiceLookup() {
        // applySeedSuppression takes the lookup as a parameter, so its callers are sites too: the
        // declaration plus exactly one call, and that call passes this::literalTexts.
        assertThat(hits(SEED_SUPPRESSION_CALL, true)).hasSize(2);
        assertThat(hits(Pattern.compile("applySeedSuppression\\([^;]*this::literalTexts\\s*\\)"), true)).hasSize(1);
    }
}
