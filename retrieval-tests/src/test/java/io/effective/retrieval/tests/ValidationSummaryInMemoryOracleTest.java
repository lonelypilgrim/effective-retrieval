package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.RuntimeIndexingSummaryBuilder;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 502 (TQ-007, RC-003): on real projects indexed with the production plugin roster, the validation
 * summary that the service and the CLI return is the summary built from the snapshot FILE the run saved.
 * Since 502 the returned summary comes from the run's in-memory snapshot, so this is the in-memory route
 * checked against the disk route, field for field and as JSON.
 *
 * <p>The three projects are named explicitly. {@code fixtures/347-identity} holds data files, not a project.
 * Each is copied to a temp dir first, so no {@code .effective-retrieval/} workspace lands in tracked sources.
 */
class ValidationSummaryInMemoryOracleTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    private static IndexingValidationSummary fromDisk(Path root, long elapsedMillis) {
        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root))
                .orElseThrow();
        return new RuntimeIndexingSummaryBuilder().build(manifest,
                new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root)),
                GenerationFreshnessState.CURRENT, elapsedMillis, 100);
    }

    @ParameterizedTest
    @ValueSource(strings = {"callsite-groundtruth", "chain", "scorecard"})
    void theServiceSummaryIsTheSummaryOfTheSavedFile(String project) throws Exception {
        Path root = copyFixture(project, tempDir.resolve(project));

        RetrievalStatus status = RetrievalRuntimeFactory.localDefault().create(root).indexProjectForced(root);

        assertThat(status.freshness()).as(project + " indexes FRESH").isEqualTo("FRESH");
        IndexingValidationSummary returned = status.validationSummary();
        IndexingValidationSummary oracle = fromDisk(root, returned.elapsedMillis());
        assertThat(returned).isEqualTo(oracle);
        assertThat(JSON.writeValueAsString(returned)).isEqualTo(JSON.writeValueAsString(oracle));
        assertThat(returned.graphLinkCount()).as(project + " has a non-trivial graph").isPositive();
        assertThat(returned.linkTypeCounts()).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"callsite-groundtruth", "chain", "scorecard"})
    void theCliPrintsTheSummaryOfTheSavedFile(String project) throws Exception {
        Path root = copyFixture(project, tempDir.resolve(project));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        // The JSON format carries no validationSummary; the plain rendering is where the CLI prints it.
        int exit = JavaRetrievalCli.execute(new String[] {"index", root.toString(), "--force", "--format", "plain"},
                RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(exit).as(stderr.toString(StandardCharsets.UTF_8)).isZero();
        String printed = summarySegment(stdout.toString(StandardCharsets.UTF_8));
        Matcher elapsed = Pattern.compile(";elapsedMillis=(\\d+);").matcher(printed);
        assertThat(elapsed.find()).isTrue();
        String oracle = render(fromDisk(root, Long.parseLong(elapsed.group(1))));
        assertThat(printed).isEqualTo(oracle);
    }

    /** The brace-balanced {@code {...}} after {@code validationSummary=} in the CLI's plain output. */
    private static String summarySegment(String output) {
        int start = output.indexOf("validationSummary=");
        assertThat(start).as("plain index output carries validationSummary: " + output).isNotNegative();
        int open = start + "validationSummary=".length();
        assertThat(output.charAt(open)).isEqualTo('{');
        int depth = 0;
        for (int i = open; i < output.length(); i++) {
            char c = output.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return output.substring(open, i + 1);
            }
        }
        throw new AssertionError("unbalanced validationSummary in: " + output);
    }

    /** The CLI's own renderer (private), so the comparison is against exactly what the CLI would print. */
    private static String render(IndexingValidationSummary summary) throws Exception {
        Method method = JavaRetrievalCli.class.getDeclaredMethod("renderSummary", IndexingValidationSummary.class);
        method.setAccessible(true);
        return (String) method.invoke(null, summary);
    }

    private static Path copyFixture(String name, Path target) throws IOException, URISyntaxException {
        URL url = Thread.currentThread().getContextClassLoader().getResource("fixtures/" + name);
        assertThat(url).as("fixture project " + name + " on the test classpath").isNotNull();
        Path source = Path.of(url.toURI());
        assertThat(Files.isDirectory(source.resolve("src"))).as(name + " is a project with sources").isTrue();
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file).toString()));
                return FileVisitResult.CONTINUE;
            }
        });
        return target;
    }
}
