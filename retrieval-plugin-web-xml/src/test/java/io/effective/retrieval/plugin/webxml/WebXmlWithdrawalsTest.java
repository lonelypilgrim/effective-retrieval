package io.effective.retrieval.plugin.webxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 477 (FR-009, spec TQ-005 mutants 9–12): web-xml declares as withdrawn exactly the prior
 * {@code web.*} artifacts the 477 rules exclude, so the shrink guard (337) accepts the upgrade while still
 * refusing any other loss.
 *
 * <p>The recorded scope comes from a real {@link WebXmlArtifactExtractor} run over a temp tree, and the
 * prior artifacts are the ones the same extractor builds from a fixture file, so the ids, producers and
 * source locations are the production shapes, not hand-written strings.
 */
class WebXmlWithdrawalsTest {

    private static final String FIXTURE = "mod/src/test/resources/web.xml";
    private static final String ROOTED = "app/WEB-INF/web.xml";
    private static final String PLAIN = "legacy/conf/web.xml";

    @TempDir
    Path projectRoot;

    @TempDir
    Path priorTree;

    @Test
    void aTestScopedPriorArtifactOutsideTheRootsThatThisRunDidNotProduceIsWithdrawn() throws IOException {
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");
        ParseRunState run = recordedRun(false);

        assertThat(verify(List.of(), prior, run, true))
                .containsExactlyInAnyOrderElementsOf(ids(prior))
                .anyMatch(id -> id.startsWith("web.mapping:"));
    }

    @Test
    void aPriorArtifactThatIsStillLiveIsNotWithdrawn() throws IOException {
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");

        assertThat(verify(prior, prior, recordedRun(false), true)).isEmpty();
    }

    @Test
    void aNonTestPathIsNotWithdrawnWhenTheWalkRan() throws IOException {
        // Mutant 9 (withdraw every missing prior web.* id) is caught here: the file is unchanged, not
        // test-scoped and outside the roots, so its loss is unexplained. Mutant 12 is caught by the
        // suppressed-walk row below (diff r1, Opus).
        List<Artifact> prior = priorArtifacts(PLAIN, "plain");

        assertThat(verify(List.of(), prior, recordedRun(false), true)).isEmpty();
    }

    @Test
    void aNonTestPathOutsideTheRootsIsWithdrawnWhenPluginRootsSuppressedTheWalk() throws IOException {
        // Mutant 12 the other way round: a withdrawal that only knew about test scope would refuse this.
        List<Artifact> prior = priorArtifacts(PLAIN, "plain");

        assertThat(verify(List.of(), prior, recordedRun(true), true)).containsExactlyInAnyOrderElementsOf(ids(prior));
    }

    @Test
    void aPathUnderAResolvedRootIsNotWithdrawn() throws IOException {
        // Mutant 11 (no resolved-root check). The walk is suppressed, so without the root check every
        // missing prior artifact would qualify; app/ is the configured root, so a file under it is still
        // read by the rooted walk and its disappearance is not something 477 explains.
        List<Artifact> prior = priorArtifacts(ROOTED, "rooted");

        assertThat(verify(List.of(), prior, recordedRun(true), true)).isEmpty();
    }

    @Test
    void aTestScopedPathUnderAResolvedRootIsNotWithdrawnWhenTheWalkRan() throws IOException {
        // Mutant 11, the plan's exact case (plan r2): a profile sourceRoots entry adds a root without
        // suppressing the walk, so the walk runs and the fixture's own directory is a resolved root. The
        // rooted walk applies no test filter, so the file is still read; its loss is not 477's doing.
        Files.createDirectories(projectRoot.resolve("mod/src/test/resources"));
        ParseRunState run = ParseRunState.create();
        new WebXmlArtifactExtractor().extract(projectRoot,
                new io.effective.retrieval.core.api.model.ProjectProfile("test", projectRoot, List.of(), List.of(),
                        Map.of(), List.of(), Map.of("web.resource", List.of("mod/src/test/resources")), null),
                d -> { }, p -> true, run);
        WebXmlWalkScope scope = run.get(WebXmlWalkScope.RUN_SLOT);
        assertThat(scope.walkSuppressed()).isFalse();
        assertThat(scope.rootPrefixes()).contains("mod/src/test/resources");
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");

        assertThat(verify(List.of(), prior, run, true)).isEmpty();
    }

    @Test
    void withoutARecordedScopeNothingIsWithdrawn() throws IOException {
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");

        assertThat(verify(List.of(), prior, ParseRunState.create(), true)).isEmpty();
    }

    @Test
    void withoutPriorFactsNothingIsWithdrawn() throws IOException {
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");

        assertThat(verify(List.of(), prior, recordedRun(false), false)).isEmpty();
    }

    @Test
    void aPriorArtifactFromAnotherProducerIsNotWithdrawn() throws IOException {
        Artifact real = priorArtifacts(FIXTURE, "fixture").get(0);
        Artifact foreign = copy(real, real.id(), "other-plugin");

        assertThat(verify(List.of(), List.of(foreign), recordedRun(false), true)).isEmpty();
    }

    @Test
    void aPriorArtifactWithAForeignEvidenceRowIsNotWithdrawn() throws IOException {
        // diff r1 (Opus): ownership needs web-xml on every evidence row, not only on the artifact.
        Artifact real = priorArtifacts(FIXTURE, "fixture").get(0);
        List<io.effective.retrieval.core.api.model.Evidence> evidence = new java.util.ArrayList<>(real.evidence());
        io.effective.retrieval.core.api.model.Evidence first = evidence.get(0);
        evidence.add(new io.effective.retrieval.core.api.model.Evidence("other-plugin", first.sourcePath(),
                first.lineStart(), first.lineEnd(), first.snippet(), first.reason(), first.confidence(),
                first.precision()));
        Artifact mixed = new Artifact(real.id(), real.kind(), real.module(), real.name(), real.qualifiedName(),
                real.summary(), real.searchableText(), real.sourceLocation(), real.fields(), real.producer(),
                real.generationId(), evidence);

        assertThat(verify(List.of(), List.of(mixed), recordedRun(false), true)).isEmpty();
    }

    @Test
    void aPriorArtifactWithoutASourcePathIsNotWithdrawn() throws IOException {
        // diff r1 (Opus): with no path there is nothing to test against the roots or test scope.
        Artifact real = priorArtifacts(FIXTURE, "fixture").get(0);
        Artifact pathless = new Artifact(real.id(), real.kind(), real.module(), real.name(), real.qualifiedName(),
                real.summary(), real.searchableText(), " ", real.fields(), real.producer(),
                real.generationId(), real.evidence());

        assertThat(verify(List.of(), List.of(pathless), ParseRunState.create(), true)).isEmpty();
        assertThat(verify(List.of(), List.of(pathless), recordedRun(true), true)).isEmpty();
    }

    @Test
    void priorFactsAreReadOnlyForMissingWebIds() throws IOException {
        // The prior snapshot is loaded lazily and holds every plugin's artifacts; the web.* prefilter keeps
        // an upgrade on a large index from reading the facts of ids web-xml never produces.
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");
        Set<String> priorIds = new java.util.LinkedHashSet<>(ids(prior));
        priorIds.add("java.type:com.acme.Gone");
        priorIds.add(prior.get(1).id());
        List<String> read = new java.util.ArrayList<>();
        RebindingContext.PriorFacts facts = new RebindingContext.PriorFacts() {
            @Override
            public String generation() {
                return "prior-generation";
            }

            @Override
            public Optional<Artifact> artifact(String id) {
                read.add(id);
                return prior.stream().filter(a -> a.id().equals(id)).findFirst();
            }

            @Override
            public Iterable<Link> linksFrom(String id) {
                return List.of();
            }
        };

        Set<String> withdrawn = WebXmlWithdrawals.verify(List.of(prior.get(1)),
                new RebindingContext(priorIds, Set.of(), recordedRun(false), facts));

        assertThat(read).containsExactly(prior.get(0).id());
        assertThat(withdrawn).containsExactly(prior.get(0).id());
    }

    @Test
    void thePluginDelegatesToTheWithdrawal() throws IOException {
        List<Artifact> prior = priorArtifacts(FIXTURE, "fixture");
        ParseRunState run = recordedRun(false);

        assertThat(new WebXmlRetrievalPlugin().reboundArtifactIds(List.of(), context(prior, run, true)))
                .containsExactlyInAnyOrderElementsOf(ids(prior));
    }

    @Test
    void theExtractorRecordsTheFirstScopeOfTheRunOnly() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/resources"));
        Files.createDirectories(projectRoot.resolve("src/main/webapp"));
        ParseRunState run = ParseRunState.create();
        WebXmlArtifactExtractor extractor = new WebXmlArtifactExtractor();
        extractor.extract(projectRoot, null, d -> { }, p -> true, run);
        WebXmlWalkScope first = run.get(WebXmlWalkScope.RUN_SLOT);
        extractor.extract(projectRoot, profile(List.of("app")), d -> { }, p -> true, run);

        assertThat(first.walkSuppressed()).isFalse();
        assertThat(first.rootPrefixes()).contains("src/main/resources", "src/main/webapp");
        assertThat((WebXmlWalkScope) run.get(WebXmlWalkScope.RUN_SLOT)).isSameAs(first);
    }

    // ---- helpers ---------------------------------------------------------------------------------------

    /**
     * A run of the real extractor over {@link #projectRoot}, whose default roots exist so they are
     * recorded; {@code suppressed} configures {@code pluginSettings.web-xml.roots: [app]}.
     */
    private ParseRunState recordedRun(boolean suppressed) throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/resources"));
        Files.createDirectories(projectRoot.resolve("src/main/webapp/WEB-INF"));
        Files.createDirectories(projectRoot.resolve("app"));
        ParseRunState run = ParseRunState.create();
        new WebXmlArtifactExtractor().extract(projectRoot, suppressed ? profile(List.of("app")) : null,
                d -> { }, p -> true, run);
        return run;
    }

    /** What the extractor builds from {@code relative} in a separate tree: the prior generation's facts. */
    private List<Artifact> priorArtifacts(String relative, String servlet) throws IOException {
        Path file = priorTree.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<?xml version=\"1.0\"?>\n<web-app>\n"
                + "<servlet><servlet-name>" + servlet + "</servlet-name>"
                + "<servlet-class>com.acme.S</servlet-class></servlet>\n"
                + "<servlet-mapping><servlet-name>" + servlet + "</servlet-name>"
                + "<url-pattern>/" + servlet + "</url-pattern></servlet-mapping>\n"
                + "</web-app>\n", StandardCharsets.UTF_8);
        Path dir = priorTree.resolve(relative).getParent();
        String rootRelative = priorTree.relativize(dir).toString().replace('\\', '/');
        List<Artifact> artifacts = new WebXmlArtifactExtractor().extract(priorTree, profile(List.of(rootRelative)),
                d -> { }, p -> true);
        assertThat(artifacts).hasSizeGreaterThanOrEqualTo(2).allMatch(a -> a.sourceLocation().equals(relative));
        return artifacts;
    }

    private static Set<String> verify(List<Artifact> current, List<Artifact> prior, ParseRunState run,
            boolean attested) {
        return WebXmlWithdrawals.verify(current, context(prior, run, attested));
    }

    private static RebindingContext context(List<Artifact> prior, ParseRunState run, boolean attested) {
        Map<String, Artifact> byId = new LinkedHashMap<>();
        prior.forEach(a -> byId.put(a.id(), a));
        RebindingContext.PriorFacts facts = attested ? new RebindingContext.PriorFacts() {
            @Override
            public String generation() {
                return "prior-generation";
            }

            @Override
            public Optional<Artifact> artifact(String id) {
                return Optional.ofNullable(byId.get(id));
            }

            @Override
            public Iterable<Link> linksFrom(String id) {
                return List.of();
            }
        } : null;
        return new RebindingContext(byId.keySet(), Set.of(), run, facts);
    }

    private static Artifact copy(Artifact a, String id, String producer) {
        return new Artifact(id, a.kind(), a.module(), a.name(), a.qualifiedName(), a.summary(), a.searchableText(),
                a.sourceLocation(), a.fields(), producer, a.generationId(), a.evidence());
    }

    private static List<String> ids(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::id).toList();
    }

    private io.effective.retrieval.core.api.model.ProjectProfile profile(List<String> roots) {
        return new io.effective.retrieval.core.api.model.ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of("web-xml", Map.of("roots", roots)), List.of(), Map.of(), null);
    }
}
