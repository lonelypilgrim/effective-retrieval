package io.effective.retrieval.tests.boundary;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T035, FR-013a, research R5): the default-walk predicate is ONE function with an enumerated set of
 * callers. This source-level guard holds the exact {@code (file, enclosing method)} multiset of
 * {@code DefaultWalkPolicy.counts(} calls (the walker decisions W1–W7 and L1–L4 of contracts/impact-control.md),
 * and every file in the two walking modules that reads {@code linksTo(}/{@code linksFrom(} together with its
 * decision. A predicate call added or removed, or a new link-reading file, fails it until the table here — and the
 * contract — says what that walker does with a default-excluded link. Behaviour is pinned per walker by the
 * {@code *ImportOnlyTest} fixtures.
 */
class DefaultWalkPolicyCallSitesTest {

    private static final List<String> MODULES = List.of("retrieval-core-api", "retrieval-graph-snapshot",
            "retrieval-core-runtime", "retrieval-mcp", "retrieval-cli");

    private static final String RT = "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/";
    private static final String GS = "retrieval-graph-snapshot/src/main/java/io/effective/retrieval/graph/snapshot/";

    /** Each predicate call, as {@code file#method}, with its count. */
    static final Map<String, Integer> CALL_SITES = Map.ofEntries(
            Map.entry(GS + "GraphTraversalService.java#findPathWithin", 1), // W3
            // W1 seed ring and W2 BFS ring: one shared ring scan since 492. Since 512 the ring scan's edge gate is
            // `admitsReverse`, which the depth-frontier detector shares, so the two decide every link alike (512
            // FR-004); the detector only reads, it never enqueues.
            Map.entry(GS + "GraphTraversalService.java#admitsReverse", 1),
            Map.entry(RT + "claims/ClaimEvaluator.java#reaches", 1), // W4
            Map.entry(RT + "service/TraverseReadModel.java#linkEligible", 1), // W5 (and W6 with `to`)
            Map.entry(RT + "service/FlowExplanationEngine.java#traverse", 1), // W6 without `to`
            Map.entry(RT + "service/GraphQueryEngine.java#aggregateWholeGraph", 1), // W7 whole-graph count
            Map.entry(RT + "service/GraphQueryEngine.java#neighborLinks", 2), // W7 both directions
            Map.entry(RT + "unreferenced/FindUnreferencedReadModel.java#noCountedLink", 1), // L1, L2
            Map.entry(RT + "smells/GraphSmellService.java#hasCountedLink", 1), // L3, L4
            // Feature 501: the packet walk and its relationship-path scan, one shared scan.
            Map.entry(RT + "context/RelatedContextGraph.java#scan", 1));

    /**
     * Every main file of the walking modules that reads adjacency, with its decision: {@code predicate} (calls
     * {@code DefaultWalkPolicy.counts}), {@code allowlist-scoped} (reads only named link types, so it never meets a
     * link it did not ask for), or {@code admits-all} (a count, statistic, diagnostic or hop lookup that counts
     * every link).
     */
    static final Map<String, String> DECIDED_FILES = Map.ofEntries(
            Map.entry(GS + "GraphTraversalService.java", "predicate"),
            Map.entry(GS + "PolymorphicCallerUnion.java", "allowlist-scoped"),
            Map.entry(RT + "claims/ClaimEvaluator.java", "predicate"),
            Map.entry(RT + "service/TraverseReadModel.java", "predicate"),
            Map.entry(RT + "service/FlowExplanationEngine.java", "predicate"),
            Map.entry(RT + "service/GraphQueryEngine.java", "predicate"),
            // Single incoming relation selected explicitly. CompanionServer admits only calls.
            Map.entry(RT + "service/IncomingEvidence.java", "allowlist-scoped"),
            Map.entry(RT + "unreferenced/FindUnreferencedReadModel.java", "predicate"),
            Map.entry(RT + "smells/GraphSmellService.java", "predicate"),
            Map.entry(RT + "architecture/ArchitectureReadModel.java", "admits-all"),
            Map.entry(RT + "review/ArchitectureFactsIndex.java", "admits-all"),
            Map.entry(RT + "structure/ArtifactStructureService.java", "admits-all"),
            Map.entry(RT + "explain/TraverseWhyNotClassifier.java", "admits-all"),
            Map.entry(RT + "explain/ExplainRelatedFormatter.java", "admits-all"),
            Map.entry(RT + "index/PriorArtifactRebinding.java", "admits-all"),
            Map.entry(RT + "context/RelatedContextGraph.java", "predicate"),
            Map.entry(RT + "coverage/TestCoverageReadModel.java", "allowlist-scoped"),
            Map.entry(RT + "coverage/TestReferenceEvidence.java", "confirmed-leaf-only"),
            Map.entry(RT + "fixcontext/FixContextReadModel.java", "allowlist-scoped"),
            Map.entry(RT + "fixcontext/risk/RiskFactProvider.java", "allowlist-scoped"),
            Map.entry(RT + "negative/rules/DoNotChangeSignatureRule.java", "allowlist-scoped"),
            Map.entry(RT + "negative/rules/DoNotEditTableRule.java", "allowlist-scoped"),
            Map.entry(RT + "negative/rules/DoNotMoveClassRule.java", "allowlist-scoped"),
            Map.entry(RT + "negative/rules/DoNotRenameRule.java", "allowlist-scoped"),
            Map.entry(RT + "negative/rules/RuleSupport.java", "allowlist-scoped"),
            Map.entry(RT + "recommendtests/RecommendTestsReadModel.java", "allowlist-scoped"),
            Map.entry(RT + "review/AssembleReviewContextService.java", "allowlist-scoped"),
            Map.entry(RT + "review/ReviewContextAssembler.java", "allowlist-scoped"),
            Map.entry(RT + "service/ImpactReadModel.java", "allowlist-scoped"),
            Map.entry(RT + "service/search/GraphExpansionReranker.java", "allowlist-scoped"),
            Map.entry(RT + "service/search/SubjectMemberSeedExpander.java", "allowlist-scoped"),
            Map.entry(RT + "trace/EntrypointTraceReadModel.java", "allowlist-scoped"),
            Map.entry(RT + "trace/TableSectionWalker.java", "allowlist-scoped"),
            Map.entry(RT + "uncertainty/UncertaintyReadModel.java", "allowlist-scoped"),
            // 493 (R12): it also reads links carrying the sites facet (any type) and decides defaultWalk=exclude in
            // place, as a fact about the link (import-only), not as a walk: no DefaultWalkPolicy.counts call.
            Map.entry(RT + "validate/ValidateRefactoringReadModel.java", "allowlist-scoped"));

    /**
     * Feature 492's reverse walk controls expansion. Feature 541 requires positive leaf evidence
     * for a one-hop inspection and never expands from it. New or removed reads must change this table.
     */
    static final Map<String, Integer> LEAF_SITES = Map.of(
            GS + "GraphTraversalService.java#scanReverse", 1,
            RT + "coverage/TestReferenceEvidence.java#qualifies", 1);

    private static final Pattern CALL = Pattern.compile("DefaultWalkPolicy(?:\\.counts\\(|::counts)");
    // A walker comparing the marking itself (LinkFacetFields.DEFAULT_WALK_LEAF) bypasses the predicate: caught too.
    private static final Pattern LEAF_CALL = Pattern.compile(
            "DefaultWalkPolicy(?:\\.leaf\\(|::leaf)|LinkFacetFields\\.DEFAULT_WALK_LEAF\\b");
    private static final Pattern ADJACENCY = Pattern.compile("\\.links(?:To|From)\\(");
    /** A member declaration at class-body indentation: its name is the token before the first parenthesis. */
    private static final Pattern MEMBER = Pattern.compile("^    (?!(?:if|for|while|switch|return|new|catch|else)\\b)"
            + "[\\w@][^=;(]*?\\b(\\w+)\\s*\\(");

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !(Files.exists(here.resolve("pom.xml"))
                && Files.exists(here.resolve("retrieval-core-runtime")))) {
            here = here.getParent();
        }
        return here;
    }

    private static List<Path> mainSources(Path root, List<String> modules) {
        List<Path> out = new ArrayList<>();
        for (String module : modules) {
            Path main = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(main)) {
                files.filter(f -> f.toString().endsWith(".java")).sorted().forEach(out::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return out;
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** {@code file#method} → number of predicate calls, over the main sources of every core module. */
    static Map<String, Integer> callSites(Path root) {
        return callSites(root, CALL);
    }

    static Map<String, Integer> callSites(Path root, Pattern pattern) {
        Map<String, Integer> out = new TreeMap<>();
        for (Path file : mainSources(root, MODULES)) {
            List<String> lines = read(file);
            if (file.getFileName().toString().equals("DefaultWalkPolicy.java")) {
                continue;
            }
            String member = "<none>";
            for (String line : lines) {
                Matcher declaration = MEMBER.matcher(line);
                if (declaration.find()) {
                    member = declaration.group(1);
                }
                Matcher call = pattern.matcher(line);
                while (call.find()) {
                    out.merge(relative(root, file) + "#" + member, 1, Integer::sum);
                }
            }
        }
        return out;
    }

    /** Main files of the two walking modules that read adjacency. */
    static TreeSet<String> adjacencyReaders(Path root) {
        TreeSet<String> out = new TreeSet<>();
        for (Path file : mainSources(root, List.of("retrieval-graph-snapshot", "retrieval-core-runtime"))) {
            if (read(file).stream().anyMatch(line -> ADJACENCY.matcher(line).find())) {
                out.add(relative(root, file));
            }
        }
        return out;
    }

    private static List<String> read(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("the predicate's call sites are exactly the decided walkers W1–W7, L1–L4")
    void thePredicateIsCalledExactlyWhereTheContractDecides() {
        Path root = repoRoot();
        assertThat(root).isNotNull();
        assertThat(callSites(root)).isEqualTo(new TreeMap<>(CALL_SITES));
    }

    @Test
    @DisplayName("only the impact ring and verified test references inspect the leaf marking")
    void theLeafPredicateHasExactlyTwoRegisteredConsumers() {
        Path root = repoRoot();
        assertThat(callSites(root, LEAF_CALL)).isEqualTo(new TreeMap<>(LEAF_SITES));
    }

    @Test
    @DisplayName("every adjacency reader in the walking modules carries a decision")
    void everyLinkReadingFileHasADecision() {
        Path root = repoRoot();
        assertThat(adjacencyReaders(root)).isEqualTo(new TreeSet<>(DECIDED_FILES.keySet()));
        assertThat(DECIDED_FILES.entrySet()).filteredOn(e -> e.getValue().equals("predicate"))
                .allSatisfy(e -> assertThat(CALL_SITES.keySet()).anyMatch(site -> site.startsWith(e.getKey() + "#")));
    }

    @Test
    @DisplayName("sabotage: an added call and an undecided reader are both reported")
    void aPlantedCallAndAPlantedReaderFail(@TempDir Path copy) throws IOException {
        Path walker = copy.resolve(RT + "service/NewWalker.java");
        Files.createDirectories(walker.getParent());
        Files.writeString(walker, """
                package x;

                class NewWalker {
                    boolean step(Object snapshot, Object link) {
                        return snapshot.linksFrom("a") != null && DefaultWalkPolicy.counts(link, false);
                    }
                }
                """);

        assertThat(callSites(copy)).containsExactly(Map.entry(RT + "service/NewWalker.java#step", 1));
        assertThat(adjacencyReaders(copy)).containsExactly(RT + "service/NewWalker.java");
    }
}
