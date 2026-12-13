package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.output.MethodTrace;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 454 (FR-003, FR-004): pins what one forced full index of the 50-class corpus does with the shipped
 * plugin set: how many {@code Files.walk} calls it makes (NEW-06), and that nothing reaches the linear
 * {@code ExtractionContext.artifactLookup()} lookup (IDX-09), dynamically or in any {@code src/main} file.
 */
@Isolated
class IndexingPassCountTest {

    /**
     * Outermost {@code Files.walk} calls in one forced full index of the 50-class corpus (evidence/count-pin.txt).
     * Not raw JFR events: the one-argument overload delegates to the depth overload (final diff gate, Opus I1).
     */
    /**
     * Feature 492 (T051): 20, up from 454's 19. The default-on references_type extractor walks each source root once
     * (490's {@code JavaTypeReferenceLinkExtractor.javaFiles}). Re-measured on the registered gate: full-index wall
     * time with the link is 41.5 s vs 42.9 s on OpenMRS and 13.8 s vs 14.3 s on Shopizer (records/{c}/index-*.json),
     * so the extra walk has no measurable share.
     *
     * <p>Feature 522: 21. The native Feign extractor walks each source root once through 344's
     * {@code SpringHttpInvokesLinkExtractor.javaFiles} (the site now counts 2). Re-measured: Fineract full index
     * 88.2 s base vs 88.1 s head, median of 3 (specs/522-feign-request-line-invokes/evidence/cost.tsv).
     */
    static final long WALKS = 21;

    /** A call of the accessor with any spacing, or a method reference to it (spec FR-004). */
    static final Pattern GUARD = Pattern.compile("(\\.|::)\\s*artifactLookup\\s*\\(\\s*\\)|::\\s*artifactLookup\\b");

    @TempDir
    Path dir;

    @Test
    @DisplayName("a forced full index walks the tree a pinned number of times and never calls artifactLookup()")
    void walkCountAndLookupCount() throws Exception {
        Path root = dir.resolve("c50");
        ServingVerificationHarness.corpus(root, 50);
        RetrievalService service = IndexingPassHarness.service(root);
        service.indexProjectForced(root);

        IndexingPassHarness.WalkSites walks = IndexingPassHarness.walkSites(dir, () -> service.indexProjectForced(root));
        MethodTrace.Result lookups = MethodTrace.trace(dir, List.of(IndexingPassHarness.LOOKUP), 1,
                () -> service.indexProjectForced(root));
        System.out.println("IDX454 walks=" + walks.walks() + " events=" + walks.events()
                + " unattributed=" + walks.unattributed() + " sites=" + walks.sites()
                + " lookups=" + lookups.count("ExtractionContext::artifactLookup")
                + " plugins=" + IndexingPassHarness.pluginIds());

        assertThat(lookups.count("ExtractionContext::artifactLookup"))
                .as("a shipped plugin now calls ExtractionContext.artifactLookup(), which runs IndexingCoordinator's "
                        + "linear filter per query (IDX-09). Measure its call volume before relying on it.")
                .isZero();
        assertThat(walks.unattributed()).as("every walk is attributed to a project frame").isZero();
        assertThat(walks.walks())
                .as("the number of outermost Files.walk calls per full index changed. NEW-06 was measured at this count "
                        + "(feature 454); re-measure the walk share before accepting a new value.")
                .isEqualTo(WALKS);
    }

    @Test
    @DisplayName("the loaded plugin set is the shipped distribution's")
    void pluginSetIsTheDistributions() throws Exception {
        assertThat(IndexingPassHarness.pluginIds())
                .as("one plugin per retrieval-plugin-* dependency of retrieval-distribution")
                .hasSize(IndexingPassHarness.distributionPluginModules(IndexingPassHarness.reactorRoot()).size());
    }

    @Test
    @DisplayName("no src/main file calls or references ExtractionContext.artifactLookup()")
    void noProductionCallerOfTheLinearLookup() throws Exception {
        Path reactor = IndexingPassHarness.reactorRoot();
        List<String> scanned = new ArrayList<>();
        List<String> matches = new ArrayList<>();
        for (Path file : productionSources(reactor)) {
            String rel = reactor.relativize(file).toString().replace('\\', '/');
            scanned.add(rel);
            if (GUARD.matcher(Files.readString(file)).find() && !rel.endsWith("/plugin/ExtractionContext.java")) {
                matches.add(rel);
            }
        }
        assertThat(scanned).as("the scan must cover the reactor's production sources").hasSizeGreaterThan(1000);
        assertThat(matches)
                .as("these files reach IndexingCoordinator's linear artifact lookup through "
                        + "ExtractionContext.artifactLookup() (IDX-09). Measure its call volume first.")
                .isEmpty();
    }

    /**
     * Every Java file under a module's src/main/java in the reactor. {@code .git}, {@code .claude} (other sessions'
     * worktrees), {@code target} and {@code node_modules} are pruned before descent, and an entry that vanishes
     * mid-scan is skipped, so a concurrent build elsewhere cannot fail or slow the scan (final diff gate, Opus I3).
     */
    static List<Path> productionSources(Path reactor) throws Exception {
        Set<String> pruned = Set.of(".git", ".claude", "target", "node_modules");
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(reactor, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                Path name = d.getFileName();
                return name != null && !d.equals(reactor) && pruned.contains(name.toString())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                String rel = reactor.relativize(f).toString().replace('\\', '/');
                if (attrs.isRegularFile() && rel.endsWith(".java") && rel.contains("/src/main/java/")) {
                    out.add(f);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    @Test
    @DisplayName("the source scan prunes .claude, target and .git before descending")
    void productionSourceScanPrunes() throws Exception {
        Path root = dir.resolve("reactor");
        for (String rel : List.of("m/src/main/java/A.java", ".claude/worktrees/w/m/src/main/java/B.java",
                "m/target/x/src/main/java/C.java", ".git/src/main/java/D.java", "m/src/test/java/E.java")) {
            Path f = root.resolve(rel);
            Files.createDirectories(f.getParent());
            Files.writeString(f, "class X {}");
        }
        assertThat(productionSources(root)).containsExactly(root.resolve("m/src/main/java/A.java"));
    }

    @Test
    @DisplayName("walkSites counts one outermost walk per Files.walk call, whichever overload")
    void walkSitesCountsOutermostCalls() throws Exception {
        Path tree = Files.createDirectories(dir.resolve("tree/a"));
        IndexingPassHarness.WalkSites oneArg = IndexingPassHarness.walkSites(dir, () -> {
            try (Stream<Path> s = Files.walk(tree)) {
                s.count();
            }
        });
        IndexingPassHarness.WalkSites depth = IndexingPassHarness.walkSites(dir, () -> {
            try (Stream<Path> s = Files.walk(tree, 3)) {
                s.count();
            }
        });
        assertThat(oneArg.walks()).as("one-argument walk").isEqualTo(1);
        assertThat(oneArg.events()).as("it delegates, so JFR records two events").isEqualTo(2);
        assertThat(depth.walks()).isEqualTo(1);
        assertThat(depth.events()).isEqualTo(1);
        assertThat(oneArg.sites()).containsOnlyKeys(
                "io.effective.retrieval.mcp.IndexingPassCountTest::walkSitesCountsOutermostCalls");
    }

    @Test
    @DisplayName("the guard pattern matches calls and method references, not same-named parameters or fields")
    void guardPatternSelfTest() {
        for (String hit : List.of("context.artifactLookup()", "ctx . artifactLookup ( )",
                "ExtractionContext::artifactLookup", "ctx::artifactLookup")) {
            assertThat(GUARD.matcher(hit).find()).as(hit).isTrue();
        }
        for (String miss : List.of("artifactLookup.apply(id)", "this.artifactLookup.apply(id)",
                "this.artifactLookup = lookup", "this.artifactLookup = Objects.requireNonNull(artifactLookup)",
                "super(projectProfile, artifactLookup);", "public ArtifactLookup artifactLookup() {",
                "Function<String, Optional<Artifact>> artifactLookup,")) {
            assertThat(GUARD.matcher(miss).find()).as(miss).isFalse();
        }
    }
}
