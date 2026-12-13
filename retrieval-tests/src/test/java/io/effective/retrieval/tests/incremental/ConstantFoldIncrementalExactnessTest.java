package io.effective.retrieval.tests.incremental;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #11 (US6, FR-011): a folded value depends on another file, so an incremental
 * re-index must equal a fresh full index of the same tree byte for byte whenever that other file changes.
 * Every row seeds a tree where all four consumers fold constants declared in {@code Names.java}, indexes it
 * with the shipped plugin set, edits the tree, re-indexes through the coordinator's own run selection (each
 * run is a fresh coordinator, so the persisted cross-file producer set is what carries over), and compares
 * the graph and the served index with a full index of a copy. A project whose consumers read only literals
 * and library constants keeps the per-file fast path. Spring and the annotation entry point are always
 * re-extracted, so the rows that pin a dependence rule (a miss, a shadowing supertype, a library constant)
 * carry it on JAX-RS and JPA, the per-file-safe producers.
 */
class ConstantFoldIncrementalExactnessTest {

    private static final String SRC = "src/main/java/org/acme/";
    private static final String USER = "jpa.entity:org.acme.JPAUser";

    @FunctionalInterface
    private interface TreeEdit {
        void apply(Path root) throws IOException;
    }

    private static List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static String names(String root, String users, String extra) {
        return """
                package org.acme;
                public interface Names {
                    String ROOT = "%s";
                    String ACCOUNTS = "/accounts";
                    String PROCESS = "/process";
                    String USERS = "%s";
                %s}
                """.formatted(root, users, extra);
    }

    /** All four consumers, each folding a constant {@code Names.java} declares. */
    private static void seed(Path root) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>org.acme</groupId>"
                + "<artifactId>acme</artifactId><version>1</version></project>\n");
        write(root, "retrieval-profile.yml", """
                pluginSettings:
                  annotation-entrypoint:
                    annotations: [FixtureEntry]
                    attributeMapping:
                      path: urlPatterns
                """);
        write(root, SRC + "Names.java", names("/api", "Accounts", ""));
        write(root, SRC + "Base.java", """
                package org.acme;
                public abstract class Base implements Names {
                }
                """);
        write(root, SRC + "FixtureEntry.java", """
                package org.acme;
                public @interface FixtureEntry { String path() default ""; }
                """);
        write(root, SRC + "JPAUser.java", """
                package org.acme;
                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Table;
                @Entity
                @Table(name = Names.USERS)
                public class JPAUser { @Id Long id; }
                """);
        write(root, SRC + "AccountResource.java", """
                package org.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path(Names.ROOT + Names.ACCOUNTS)
                public class AccountResource {
                    @GET public String list() { return ""; }
                }
                """);
        write(root, SRC + "OrderController.java", """
                package org.acme;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;
                @RestController
                public class OrderController extends Base {
                    // Inherited through Base: in scope in the body only (a class-level annotation cannot see it).
                    @GetMapping(ROOT + "/orders") public String list() { return ""; }
                }
                """);
        write(root, SRC + "ProcessJob.java", """
                package org.acme;
                public class ProcessJob {
                    @FixtureEntry(path = Names.PROCESS) public void run() { }
                }
                """);
        write(root, SRC + "Unrelated.java", """
                package org.acme;
                public class Unrelated { public int n() { return 1; } }
                """);
    }

    private record Outcome(IndexingManifest incremental, GraphSnapshot snapshot) {
    }

    /**
     * Seeds, indexes, applies each edit followed by a re-index, and compares the last re-index with a fresh
     * full index of a copy: graph artifacts and links, and the served index with generation ids excluded.
     */
    private static Outcome oracle(Path workA, Path workB, TreeEdit seed, TreeEdit... edits) throws IOException {
        Path a = workA.resolve("proj");
        Files.createDirectories(a);
        seed.apply(a);
        IncrementalOracleHarness.index(a, plugins());
        IndexingManifest last = null;
        for (TreeEdit edit : edits) {
            edit.apply(a);
            last = IncrementalOracleHarness.index(a, plugins());
            assertThat(IncrementalOracleHarness.runType(last)).as("a re-index, never a NOOP")
                    .isIn(RunType.INCREMENTAL_REINDEX, RunType.INCREMENTAL_FALLBACK);
        }
        Path b = workB.resolve("proj");
        Files.createDirectories(b);
        IncrementalOracleHarness.copyTreeExcludingWorkspace(a, b);
        IncrementalOracleHarness.index(b, plugins());
        assertThat(IncrementalOracleHarness.asComparableMap(IncrementalOracleHarness.capture(a)))
                .as("incremental graph == fresh full graph")
                .isEqualTo(IncrementalOracleHarness.asComparableMap(IncrementalOracleHarness.capture(b)));
        assertThat(IncrementalOracleHarness.captureServedGenExcluded(a))
                .as("incremental served index == fresh full served index")
                .isEqualTo(IncrementalOracleHarness.captureServedGenExcluded(b));
        return new Outcome(last, new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(a)));
    }

    private static Artifact only(GraphSnapshot snapshot, String kind, String handlerType) {
        List<Artifact> matches = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(artifact -> kind.equals(artifact.kind()) && artifact.id().contains(handlerType)).toList();
        assertThat(matches).as(kind + " " + handlerType).hasSize(1);
        return matches.get(0);
    }

    private static Object urls(GraphSnapshot snapshot, String kind, String handlerType) {
        return only(snapshot, kind, handlerType).fields().get("urlPatterns");
    }

    private static boolean narrowed(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS));
    }

    /** The per-file-safe producers the previous generation's cross-file reads removed from the safe set. */
    @SuppressWarnings("unchecked")
    private static List<String> narrowedPlugins(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS))
                .flatMap(d -> ((List<String>) d.details().get("pluginIds")).stream()).toList();
    }

    @Test
    void aConstantEditReachesEveryConsumerAsAFreshIndexWould(@TempDir Path workA, @TempDir Path workB)
            throws IOException {
        Outcome outcome = oracle(workA, workB, ConstantFoldIncrementalExactnessTest::seed,
                root -> write(root, SRC + "Names.java", names("/v2", "Members", "").replace("/process", "/run")));
        assertThat(IncrementalOracleHarness.runType(outcome.incremental())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(narrowed(outcome.incremental())).as("the previous run recorded cross-file producers").isTrue();
        GraphSnapshot after = outcome.snapshot();
        assertThat(urls(after, "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of("/v2/accounts"));
        assertThat(urls(after, "spring.endpoint", "OrderController")).isEqualTo(List.of("/v2/orders"));
        assertThat(urls(after, "entrypoint.annotated", "ProcessJob")).isEqualTo(List.of("/run"));
        Artifact user = after.artifact(USER).orElseThrow();
        assertThat(user.fields()).containsEntry("table", "Members").containsEntry("tableConfidence", "EXACT");
        assertThat(after.artifact((String) user.fields().get("tableId"))).isPresent();
    }

    /**
     * JAX-RS and JPA are per-file-safe producers: here their only cross-file fact is an unbound name, so only
     * the recorded miss can make the coordinator re-extract them when the name becomes bindable. The edit is a
     * single modify (a top-level class added to the existing {@code Names.java}), so the run is incremental.
     */
    @Test
    void anEditThatMakesAnUnboundNameBindableFoldsIt(@TempDir Path workA, @TempDir Path workB) throws IOException {
        Outcome outcome = oracle(workA, workB, root -> {
            seed(root);
            write(root, SRC + "ProcessJob.java", """
                    package org.acme;
                    public class ProcessJob {
                        @FixtureEntry(path = Names.LATE) public void run() { }
                    }
                    """);
            write(root, SRC + "AccountResource.java", """
                    package org.acme;
                    import jakarta.ws.rs.GET;
                    import jakarta.ws.rs.Path;
                    @Path(Late.PATH)
                    public class AccountResource {
                        @GET public String list() { return ""; }
                    }
                    """);
            write(root, SRC + "JPAUser.java", """
                    package org.acme;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Id;
                    import jakarta.persistence.Table;
                    @Entity
                    @Table(name = Late.USERS)
                    public class JPAUser { @Id Long id; }
                    """);
        }, root -> write(root, SRC + "Names.java", names("/api", "Accounts", "    String LATE = \"/late\";\n") + """
                final class Late {
                    static final String PATH = "/late";
                    static final String USERS = "LateUsers";
                }
                """));
        assertThat(IncrementalOracleHarness.runType(outcome.incremental())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(narrowedPlugins(outcome.incremental())).contains("jaxrs", "jpa-hibernate");
        assertThat(urls(outcome.snapshot(), "entrypoint.annotated", "ProcessJob")).isEqualTo(List.of("/late"));
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of("/late"));
        assertThat(outcome.snapshot().artifact(USER).orElseThrow().fields())
                .containsEntry("table", "LateUsers").containsEntry("tableConfidence", "EXACT");
    }

    @Test
    void aShadowingDeclarationAddedToAnExistingFileWins(@TempDir Path workA, @TempDir Path workB)
            throws IOException {
        Outcome outcome = oracle(workA, workB, ConstantFoldIncrementalExactnessTest::seed,
                root -> write(root, SRC + "Base.java", """
                        package org.acme;
                        public abstract class Base implements Names {
                            public static final String ROOT = "/shadow";
                        }
                        """));
        assertThat(urls(outcome.snapshot(), "spring.endpoint", "OrderController")).isEqualTo(List.of("/shadow/orders"));
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of("/api/accounts"));
    }

    /**
     * A JAX-RS method value whose name misses in a project supertype and hits in the enclosing type of the
     * same file: only the recorded miss makes the coordinator re-extract the per-file-safe JAX-RS producer
     * when the supertype gains the field, which then shadows the enclosing one (JLS 6.4.1).
     */
    @Test
    void aJaxrsNameThatMissedInAProjectSupertypeIsShadowedWhenTheSupertypeGainsIt(@TempDir Path workA,
            @TempDir Path workB) throws IOException {
        TreeEdit base = root -> write(root, SRC + "ResourceBase.java", """
                package org.acme;
                public abstract class ResourceBase {
                }
                """);
        Outcome outcome = oracle(workA, workB, root -> {
            seed(root);
            base.apply(root);
            write(root, SRC + "AccountResource.java", """
                    package org.acme;
                    import jakarta.ws.rs.GET;
                    import jakarta.ws.rs.Path;
                    public class AccountResource {
                        static final String SUB = "/outer";
                        @Path("/r")
                        public static class Inner extends ResourceBase {
                            @GET @Path(SUB) public String list() { return ""; }
                        }
                    }
                    """);
        }, root -> write(root, SRC + "ResourceBase.java", """
                package org.acme;
                public abstract class ResourceBase {
                    public static final String SUB = "/shadow";
                }
                """));
        assertThat(IncrementalOracleHarness.runType(outcome.incremental())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(narrowedPlugins(outcome.incremental())).contains("jaxrs");
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "Inner")).isEqualTo(List.of("/r/shadow"));
    }

    /**
     * Final diff gate I1, end to end: the declaring file of an explicitly imported constant stops parsing and
     * is then fixed, each a single modify. While it does not parse the refusal is external, so only the
     * incomplete table keeps JPA cross-file, which the fix's run reports as a narrowed producer. (That run
     * itself falls back for an unrelated reason, {@code unsafe_owned_file_modified}; exactness is asserted
     * either way.)
     */
    @Test
    void aDeclaringFileThatStopsParsingAndIsFixedStillMatches(@TempDir Path workA, @TempDir Path workB)
            throws IOException {
        String tables = """
                package org.acme.consts;
                public final class Tables { public static final String USERS = "SyncopeUser"; }
                """;
        Outcome outcome = oracle(workA, workB, root -> {
            seed(root);
            write(root, "src/main/java/org/acme/consts/Tables.java", tables);
            write(root, SRC + "JPAUser.java", """
                    package org.acme;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Id;
                    import jakarta.persistence.Table;
                    import org.acme.consts.Tables;
                    @Entity
                    @Table(name = Tables.USERS)
                    public class JPAUser { @Id Long id; }
                    """);
        }, root -> write(root, "src/main/java/org/acme/consts/Tables.java", tables.replace("; }", " }")),
                root -> write(root, "src/main/java/org/acme/consts/Tables.java", tables));
        assertThat(narrowedPlugins(outcome.incremental())).as("the broken generation recorded JPA as cross-file")
                .contains("jpa-hibernate");
        assertThat(outcome.snapshot().artifact(USER).orElseThrow().fields())
                .containsEntry("table", "SyncopeUser").containsEntry("tableConfidence", "EXACT");
    }

    @Test
    void anUnchangedRestartThenAConstantEditStillMatches(@TempDir Path workA, @TempDir Path workB)
            throws IOException {
        Outcome outcome = oracle(workA, workB, ConstantFoldIncrementalExactnessTest::seed,
                root -> { },
                root -> write(root, SRC + "Names.java", names("/v3", "Accounts", "")));
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of("/v3/accounts"));
    }

    @Test
    void addingTheDeclaringFileBindsTheName(@TempDir Path workA, @TempDir Path workB) throws IOException {
        Outcome outcome = oracle(workA, workB, root -> {
            seed(root);
            write(root, SRC + "OrderController.java", """
                    package org.acme;
                    import org.springframework.web.bind.annotation.GetMapping;
                    import org.springframework.web.bind.annotation.RequestMapping;
                    import org.springframework.web.bind.annotation.RestController;
                    @RestController
                    @RequestMapping(Extra.ROOT)
                    public class OrderController {
                        @GetMapping("/orders") public String list() { return ""; }
                    }
                    """);
        }, root -> write(root, SRC + "Extra.java", """
                package org.acme;
                public final class Extra { public static final String ROOT = "/extra"; private Extra() { } }
                """));
        assertThat(urls(outcome.snapshot(), "spring.endpoint", "OrderController")).isEqualTo(List.of("/extra/orders"));
    }

    @Test
    void deletingTheDeclaringFileUnbindsEveryConsumer(@TempDir Path workA, @TempDir Path workB) throws IOException {
        Outcome outcome = oracle(workA, workB, ConstantFoldIncrementalExactnessTest::seed, root -> {
            Files.delete(root.resolve(SRC + "Names.java"));
            write(root, SRC + "Base.java", """
                    package org.acme;
                    public abstract class Base {
                    }
                    """);
        });
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of());
        assertThat(urls(outcome.snapshot(), "spring.endpoint", "OrderController")).isEqualTo(List.of());
        assertThat(only(outcome.snapshot(), "entrypoint.annotated", "ProcessJob").fields())
                .doesNotContainKey("urlPatterns");
        assertThat(outcome.snapshot().artifact(USER).orElseThrow().fields())
                .containsEntry("table", "JPAUser").containsEntry("tableConfidence", "INFERRED");
    }

    @Test
    void renamingTheDeclaringFileUnbindsItsOldName(@TempDir Path workA, @TempDir Path workB) throws IOException {
        Outcome outcome = oracle(workA, workB, ConstantFoldIncrementalExactnessTest::seed, root -> {
            Files.delete(root.resolve(SRC + "Names.java"));
            write(root, SRC + "Paths.java", names("/api", "Accounts", "").replace("interface Names", "interface Paths"));
            write(root, SRC + "Base.java", """
                    package org.acme;
                    public abstract class Base implements Paths {
                    }
                    """);
        });
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource")).isEqualTo(List.of());
        assertThat(urls(outcome.snapshot(), "spring.endpoint", "OrderController"))
                .as("ROOT is still inherited, now through Paths").isEqualTo(List.of("/api/orders"));
    }

    @Test
    void aLibraryOnlyProjectKeepsThePerFileFastPath(@TempDir Path workA, @TempDir Path workB) throws IOException {
        TreeEdit libraryOnly = root -> {
            seed(root);
            Files.delete(root.resolve(SRC + "Names.java"));
            write(root, SRC + "Base.java", """
                    package org.acme;
                    public abstract class Base {
                    }
                    """);
            write(root, SRC + "AccountResource.java", """
                    package org.acme;
                    import jakarta.ws.rs.GET;
                    import jakarta.ws.rs.Path;
                    import jakarta.ws.rs.core.MediaType;
                    @Path("/api" + "/accounts")
                    public class AccountResource {
                        @GET public String list() { return ""; }
                        @GET @Path("/x/" + MediaType.APPLICATION_JSON) public String json() { return ""; }
                    }
                    """);
            write(root, SRC + "OrderController.java", """
                    package org.acme;
                    import org.springframework.web.bind.annotation.GetMapping;
                    import org.springframework.web.bind.annotation.RequestMapping;
                    import org.springframework.web.bind.annotation.RestController;
                    import org.lib.Paths;
                    @RestController
                    @RequestMapping(Paths.ROOT)
                    public class OrderController {
                        @GetMapping("/orders") public String list() { return ""; }
                    }
                    """);
            write(root, SRC + "JPAUser.java", """
                    package org.acme;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Id;
                    import jakarta.persistence.Table;
                    import org.lib.Tables;
                    @Entity
                    @Table(name = Tables.USERS)
                    public class JPAUser { @Id Long id; }
                    """);
            write(root, SRC + "ProcessJob.java", """
                    package org.acme;
                    public class ProcessJob {
                        @FixtureEntry(path = "/process") public void run() { }
                    }
                    """);
        };
        Outcome outcome = oracle(workA, workB, libraryOnly, root -> write(root, SRC + "Unrelated.java", """
                package org.acme;
                public class Unrelated { public int n() { return 2; } }
                """));
        assertThat(IncrementalOracleHarness.runType(outcome.incremental())).isEqualTo(RunType.INCREMENTAL_REINDEX);
        assertThat(narrowed(outcome.incremental())).as("no plugin read another file's constant").isFalse();
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource#list")).isEqualTo(List.of("/api/accounts"));
        assertThat(urls(outcome.snapshot(), "jaxrs.endpoint", "AccountResource#json")).isEqualTo(List.of());
        assertThat(urls(outcome.snapshot(), "spring.endpoint", "OrderController")).isEqualTo(List.of());
        assertThat(outcome.snapshot().artifact(USER).orElseThrow().fields())
                .containsEntry("table", "JPAUser").containsEntry("tableConfidence", "INFERRED");
    }
}
