package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 349 (rule 50, SC-004(c), SC-011(b)) — the census's PREDICTED origin equals the resolver's
 * ACTUAL origin, per path.
 *
 * <p><b>Why this test exists and the census report does not replace it.</b> The census derives its
 * predicted origin from the NAMING question alone and never calls {@code resolve()} (FR-001c-2). That
 * is what makes this comparison able to fail: two independently derived answers are being checked
 * against each other. A predicted column computed from the resolver would agree with the resolver by
 * construction — a guard that cannot fail — and a census *report* frozen after the fact is a record,
 * not a test.
 *
 * <p>The fixture carries all three naming shapes the plan gate named, including the two a naive
 * "is it in a &lt;modules&gt; chain?" reading gets wrong.
 */
class SourceRootCensusAgreesWithResolverTest {

    @TempDir
    Path root;

    @Test
    void everyPredictedOriginEqualsTheResolversActualOriginForThatPath() throws Exception {
        // (a) FR-010a — a root pom with NO <modules>: appears in no chain, yet is maven-inferred.
        // Deliberately NOT combined with an aggregator, because a pom cannot be both.
        write("pom.xml", "<project><artifactId>solo</artifactId></project>");
        mkdirs("src/main/java", "src/test/java");
        // (b) a settings-named module, resolved against its own settings file's directory.
        write("sub/settings.gradle", "include \":svc\"\n");
        mkdirs("sub/svc/src/main/java", "sub/svc/src/test/java");
        // (c) a component-layout module.
        mkdirs("framework/entity/src/main/java");
        // (d) reached by no name at all.
        mkdirs("orphan/src/main/resources");

        assertPredictionMatchesResolver();
    }

    @Test
    void anAggregatorRootsOwnDirectoriesArePredictedAsComplementAndResolveThatWay() throws Exception {
        // FR-010b — the opposite answer from FR-010a, and the other row a naive reading gets wrong.
        write("pom.xml", "<project><modules><module>child</module></modules></project>");
        write("child/pom.xml", "<project><artifactId>child</artifactId></project>");
        mkdirs("src/main/java", "child/src/main/java");

        Map<String, String> predicted = predictedByPath();
        assertThat(predicted).containsEntry("src/main/java", "filesystem-complement");
        assertThat(predicted).containsEntry("child/src/main/java", "maven-inferred");
        assertPredictionMatchesResolver();
    }

    @Test
    void aCommentedOutModuleIsNotADeclarationAndItsDirectoryIsComplement() throws Exception {
        // Measured on karaf and roller, which both carry `<!-- <module>x</module> -->`. A text scan
        // that does not strip XML comments predicts `maven-inferred` for these four directories; the
        // production detector parses XML, sees no module, and correctly assigns
        // `filesystem-complement`. Without this case the census's own column is wrong on real corpora
        // and nothing in the build says so.
        write("pom.xml", "<project><modules>\n"
                + "  <module>live</module>\n"
                + "  <!-- <module>commented</module> -->\n"
                + "</modules></project>");
        write("live/pom.xml", "<project><artifactId>live</artifactId></project>");
        mkdirs("live/src/main/java", "commented/src/main/java");

        Map<String, String> predicted = predictedByPath();
        assertThat(predicted).containsEntry("live/src/main/java", "maven-inferred");
        assertThat(predicted).containsEntry("commented/src/main/java", "filesystem-complement");
        assertPredictionMatchesResolver();
    }

    @Test
    void aDirectoryNamedByBothMavenAndGradleIsPredictedAndResolvedAsMavenInferred() throws Exception {
        write("pom.xml", "<project><modules><module>both</module></modules></project>");
        write("settings.gradle", "include \"both\"\n");
        mkdirs("both/src/main/java");

        assertThat(predictedByPath()).containsEntry("both/src/main/java", "maven-inferred");
        assertPredictionMatchesResolver();
    }

    @Test
    void theCensusAcceptedSetEqualsTheResolversRootSet() throws Exception {
        write("settings.gradle", "include \"svc\"\n");
        mkdirs("svc/src/main/java", "svc/src/test/java", "loose/src/main/resources",
                "build/ignored/src/main/java", ".hidden/src/main/java");

        // The census sees every conventional directory; production PUBLISHES a complement root only
        // for the two Java kinds (a complement resource root would replace config plugins'
        // whole-tree defaults). The rule is mirrored here explicitly rather than hidden inside the
        // census, so the comparison stays between two independently stated things.
        // Calls the census's OWN published() predicate rather than re-stating the rule here — a test
        // that re-implements the filter cannot catch census/resolver drift on that rule.
        List<SourceRootCensus.Candidate> candidates = SourceRootCensus.scanUnpruned(root);
        SourceRootCensus.NamingIndex naming = SourceRootCensus.NamingIndex.of(root);
        java.util.Set<String> namedKinds = SourceRootCensus.namedKinds(naming, candidates);
        List<String> accepted = candidates.stream()
                .filter(candidate -> candidate.refusalReason() == null)
                .filter(candidate -> SourceRootCensus.published(naming, namedKinds, candidate.path(),
                        ConventionalSourceLayout.kindOf(candidate.path()).orElseThrow()))
                .map(SourceRootCensus.Candidate::path).sorted().toList();
        List<String> resolved = resolvedRoots().stream()
                .map(ProjectProfileRootResolver.ResolvedRoot::path).sorted().toList();

        assertThat(accepted).isEqualTo(resolved);
    }

    @Test
    void aGerritShapedTreePublishesNOTHINGAndSaysTheScanRan() throws Exception {
        // Locks FR-003a against SC-006's superseded reading. One conventional directory, reached by
        // no named detector: the complement proposes it, the publication rule withholds it.
        mkdirs("e2e-tests/src/test/resources", "java/com/example", "javatests/com/example");

        assertThat(resolvedRoots()).isEmpty();
        assertThat(new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root, null)
                .diagnostics())
                .extracting(diagnostic -> diagnostic.code())
                .contains("profile.source_root_fallback");
        // assertPredictionMatchesResolver() is deliberately NOT called: it asserts a non-empty root
        // set, and an empty one is the whole point here.
    }

    @Test
    void neitherTheCensusNorProductionFollowsADirectorySymlink() throws Exception {
        // FR-001a permits the census a different TRAVERSAL (unpruned), not a different candidate SET.
        // Production's walkFileTree runs without FOLLOW_LINKS; the census used Files.list, which
        // follows. An in-tree alias to a conventional tree was therefore a census hit and a
        // production miss, and the delta rows would disagree with resolve() on any corpus using
        // directory symlinks.
        mkdirs("real/src/main/java");
        Files.createSymbolicLink(root.resolve("alias"), root.resolve("real"));

        assertThat(SourceRootCensus.scanUnpruned(root))
                .extracting(SourceRootCensus.Candidate::path)
                .containsExactly("real/src/main/java");
        assertThat(resolvedRoots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("real/src/main/java");
    }

    @Test
    void theCensusPruneCountEqualsWhatProductionNeverEnumerates() throws Exception {
        // The census walks UNPRUNED so it can size this population; production prunes at an accepted
        // conventional directory and never sees it. The count is the published divergence.
        mkdirs("a/src/main/java/inner/src/test/java", "a/src/main/java/inner/src/main/resources");

        assertThat(SourceRootCensus.prunedInProduction(root)).isEqualTo(2);
        assertThat(resolvedRoots()).extracting(ProjectProfileRootResolver.ResolvedRoot::path)
                .containsExactly("a/src/main/java");
    }

    private void assertPredictionMatchesResolver() {
        Map<String, String> predicted = predictedByPath();
        assertThat(resolvedRoots())
                .isNotEmpty()
                .allSatisfy(resolved -> assertThat(tuple(resolved.path(), resolved.origin()))
                        .as("predicted origin for %s", resolved.path())
                        .isEqualTo(tuple(resolved.path(), predicted.get(resolved.path()))));
    }

    private Map<String, String> predictedByPath() {
        return SourceRootCensus.scanUnpruned(root).stream()
                .filter(candidate -> candidate.refusalReason() == null)
                .collect(Collectors.toMap(SourceRootCensus.Candidate::path,
                        candidate -> SourceRootCensus.predictedOrigin(root, candidate.path())));
    }

    private List<ProjectProfileRootResolver.ResolvedRoot> resolvedRoots() {
        return new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root, null).roots();
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }
}
