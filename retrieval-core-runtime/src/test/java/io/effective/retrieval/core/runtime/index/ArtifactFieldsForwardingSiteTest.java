package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 354, US3. Pins the one production call that forwards an existing {@code Artifact.fields()}
 * map into a new {@code Artifact} — the site the compact field map's identity fast-path exists for.
 *
 * <p><b>This is documentation with teeth, not a safety gate.</b> Sharing an instance is always safe:
 * {@code CompactFieldMap} is immutable, so a forwarded map is observationally identical to a copy of
 * it. What the scan protects is the <em>claim</em> — the list of places the fast-path actually fires,
 * which is how anyone later judges whether it is worth keeping. A list that silently drifts is a
 * measurement nobody can reproduce.
 *
 * <p><b>What this scan can and cannot see, stated so the count is not over-read.</b> It matches a
 * literal {@code .fields()} <em>inside the constructor's argument text</em>. A forward that travels
 * through a variable, a field or an array is invisible to it — and there is exactly such a site:
 * {@code InMemoryGraphSnapshot} stores {@code a.fields()} into its {@code artifactFields} column
 * (`:136`) and passes it back in at {@code materializeArtifact} (`:443`). That one is covered
 * behaviourally instead, by
 * {@code CompactFieldMapSnapshotOrderTest.materializationSharesTheSnapshotsFieldMapInstance}. So the
 * count below is <b>constructor-argument forwards</b>, not "all forwards", and the class javadoc of
 * that snapshot test carries the third site.
 *
 * <p><b>This claim has been wrong twice, which is why it is pinned at all.</b> The plan first
 * attributed forwarding to role assignment: wrong — {@code RoleAssignmentService.fieldsWithRole}
 * always builds a fresh {@code LinkedHashMap} and always writes a role key, and so do the dedup
 * rewrite in {@code IndexingCoordinator} and {@code ArtifactConflictResolver}. The first version of
 * this scan then reported exactly one site, because it walked two modules and matched a bare
 * {@code \w+.fields()}; widened to every module and to chained receivers it finds two. The third,
 * variable-mediated one was found by a reviewer reading the snapshot column — not by this scan, and
 * this scan still cannot see it.
 */
class ArtifactFieldsForwardingSiteTest {

    /**
     * EVERY module's production sources, discovered rather than listed: a scan that names two roots
     * greens while a forwarding site sits in a plugin, which is the failure mode this test exists to
     * prevent. The repository root is the parent of this module.
     */
    private static final Path REPOSITORY_ROOT = Path.of("..");

    /** {@code new Artifact(} through its closing {@code );}, across lines. */
    private static final Pattern CONSTRUCTION = Pattern.compile("new Artifact\\((.*?)\\);", Pattern.DOTALL);

    /**
     * Any {@code .fields()} call appearing as a constructor argument, including a chained receiver
     * ({@code x.y.fields()}) and a call result ({@code lookup(id).fields()}) — a pattern anchored on a
     * bare identifier would miss both.
     */
    private static final Pattern FORWARDED_FIELDS = Pattern.compile("\\.fields\\(\\)");

    private record Site(String file, String snippet) {
    }

    private static List<Path> productionRoots() throws IOException {
        try (Stream<Path> modules = Files.list(REPOSITORY_ROOT)) {
            List<Path> roots = modules
                    .map(module -> module.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
            assertThat(roots)
                    .as("the scan must find every module's production sources; a shrinking root list "
                            + "would silently narrow this guard rather than fail it")
                    .hasSizeGreaterThanOrEqualTo(30);
            return roots;
        }
    }

    private static List<Site> forwardingSites() throws IOException {
        List<Site> sites = new ArrayList<>();
        for (Path root : productionRoots()) {
            try (Stream<Path> sources = Files.walk(root)) {
                for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(source);
                    Matcher construction = CONSTRUCTION.matcher(text);
                    while (construction.find()) {
                        String arguments = construction.group(1);
                        if (FORWARDED_FIELDS.matcher(arguments).find()) {
                            sites.add(new Site(source.getFileName().toString(), arguments));
                        }
                    }
                }
            }
        }
        return sites;
    }

    /**
     * The three sites, named. All are safe — the map is immutable — and all are where FR-007's
     * fast-path pays:
     *
     * <ul>
     *   <li>{@code IndexingCoordinator.applySummarize} (feature 051 D5) rebuilds an artifact when a
     *       plugin's {@code summarize} override changes its summary. Narrow: only artifacts whose
     *       plugin overrides {@code summarize}.</li>
     *   <li>{@code GraphSnapshotStore.canonicalArtifactBytes} (feature 173 C1) builds a
     *       generationId-normalized artifact purely to serialize it for a signature — and
     *       {@code SnapshotSignature.digest} calls it for <b>every artifact</b> on the persist path.
     *       That is one full field-map copy per artifact per persist today, on exactly the phase this
     *       feature exists to shrink.</li>
     *   <li>{@code CrossFileAggregateAssembly.assembleGroup} (feature 499) builds one record per declared
     *       cross-file aggregate id from its per-file contributions, forwarding the contributions'
     *       shared {@code fields()} map (identical across the group by the identity check). Narrow:
     *       only ids of a declared aggregate kind ({@code external.java.type} today).</li>
     * </ul>
     *
     * <p>A third, variable-mediated forward exists and is deliberately not counted here — see the
     * class javadoc. A new site appearing is not a defect: it is a change to the claim above, and it
     * should be read and then written down.
     */
    @Test
    void theThreeConstructorArgumentForwardsAreTheKnownOnes() throws IOException {
        List<Site> sites = forwardingSites();

        assertThat(sites)
                .as("the fast-path's reach is a published claim; a fourth site changes it")
                .hasSize(3);
        assertThat(sites).extracting(Site::file)
                .containsExactlyInAnyOrder("IndexingCoordinator.java", "GraphSnapshotStore.java",
                        "CrossFileAggregateAssembly.java");
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.file()).isEqualTo("IndexingCoordinator.java");
            assertThat(site.snippet()).contains("a.fields()").contains("summary");
        });
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.file()).isEqualTo("GraphSnapshotStore.java");
            assertThat(site.snippet()).contains("artifact.fields()")
                    .contains("SIGNATURE_GENERATION_SENTINEL");
        });
        assertThat(sites).anySatisfy(site -> {
            assertThat(site.file()).isEqualTo("CrossFileAggregateAssembly.java");
            assertThat(site.snippet()).contains("identity.fields()").contains("AggregateEvidence.assemble");
        });
    }

    /**
     * The three rewrites that look like forwarding sites and are not. Each copies into a fresh
     * {@code LinkedHashMap} before constructing, so each defeats the fast-path by design — and each
     * would start forwarding if someone "optimised" the copy away without reading this.
     */
    @Test
    void theThreeNearMissRewritesStillCopyRatherThanForward() throws IOException {
        assertThat(Files.readString(Path.of("src/main/java/io/effective/retrieval/core/runtime/index/"
                + "RoleAssignmentService.java")))
                .contains("Map<String, Object> fields = new LinkedHashMap<>(existing == null ? Map.of() : existing);");
        assertThat(Files.readString(Path.of("src/main/java/io/effective/retrieval/core/runtime/index/"
                + "ArtifactConflictResolver.java")))
                .contains("Map<String, Object> fields = new LinkedHashMap<>(survivor.fields());");
        assertThat(Files.readString(Path.of("src/main/java/io/effective/retrieval/core/runtime/index/"
                + "IndexingCoordinator.java")))
                .contains("Map<String, Object> fields = new LinkedHashMap<>(artifact.fields());");
    }
}
