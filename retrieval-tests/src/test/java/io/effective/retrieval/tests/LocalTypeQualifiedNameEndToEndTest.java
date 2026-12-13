package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.IndexCapture;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 519 (SC-001): local and anonymous-body types indexed through the shipped plugin set, then resolved
 * through both served surfaces (US1); a local class and a same-named top-level class both survive indexing
 * (US2); links into and out of a local class name its stored ids (US3); and an incremental run over a file with
 * local types equals a forced rebuild (FR-007).
 */
class LocalTypeQualifiedNameEndToEndTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MERGED = "index.duplicate_artifact_merged";
    private static final String JOURNAL = """
            package com.acme.ledger;

            public class Journal {
                long base() {
                    return 0L;
                }

                public long post() {
                    class Draft {
                        long total() {
                            Journal journal = new Journal();
                            return journal.base();
                        }

                        class Deeper {
                        }
                    }
                    Runnable task = new Runnable() {
                        class Helper {
                        }

                        public void run() {
                        }
                    };
                    Draft draft = new Draft();
                    return draft.total();
                }
            }
            """;

    private static void write(Path root, String relative, String body) throws Exception {
        Path file = root.resolve("src/main/java").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    private static GraphSnapshot snapshot(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static List<String> ids(Path root) {
        return StreamSupport.stream(snapshot(root).artifacts().spliterator(), false).map(Artifact::id).sorted()
                .toList();
    }

    private static List<String> edges(Path root, String type) {
        GraphSnapshot snapshot = snapshot(root);
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(link -> type.equals(link.type()))
                .map(link -> link.sourceId() + " -> " + link.targetId()).sorted().toList();
    }

    /** US1 and US3 over the shipped plugin set, through the CLI index verb and both resolve surfaces. */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Served {

        private Path projectRoot;

        private RetrievalService service;

        /** A per-class {@code @TempDir} field is not injected before {@code @BeforeAll}; a parameter is. */
        @BeforeAll
        void indexTheTree(@TempDir Path root) throws Exception {
            projectRoot = root;
            write(projectRoot, "com/acme/ledger/Journal.java", JOURNAL);
            service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                    new RetrievalCliFacade(service),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
        }

        private JsonNode resolve(String name) throws Exception {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int code = JavaRetrievalCli.execute(new String[]{"resolve", "--format", "json", "--name", name},
                    new RetrievalCliFacade(service), new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            assertThat(code).isZero();
            String cli = out.toString(StandardCharsets.UTF_8).trim();
            String mcp = ResponseJson.toJson(
                    new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(Map.of("name", name)));
            assertThat(cli).as("CLI JSON equals the MCP payload for " + name).isEqualTo(mcp);
            return JSON.readTree(cli);
        }

        private String unique(String name) throws Exception {
            JsonNode reply = resolve(name);
            assertThat(reply.path("noExactMatch").isMissingNode()).as(name + " is not a checked absence").isTrue();
            return reply.path("unique").path("artifactId").asText();
        }

        @Test
        void everyEnclosingClassSpellingOfALocalClassResolvesToIt() throws Exception {
            String draft = "java.class:com.acme.ledger.Journal.Draft";
            assertThat(unique("Draft")).isEqualTo(draft);
            assertThat(unique("Journal.Draft")).isEqualTo(draft);
            assertThat(unique("ledger.Journal.Draft")).isEqualTo(draft);
            assertThat(unique("com.acme.ledger.Journal.Draft")).isEqualTo(draft);
        }

        @Test
        void anAnonymousBodyTypeAndATypeNestedInALocalClassResolveByTheirEnclosingClasses() throws Exception {
            assertThat(unique("Journal.Helper")).isEqualTo("java.class:com.acme.ledger.Journal.Helper");
            assertThat(unique("Journal.Draft.Deeper")).isEqualTo("java.class:com.acme.ledger.Journal.Draft.Deeper");
            assertThat(unique("Draft.Deeper")).isEqualTo("java.class:com.acme.ledger.Journal.Draft.Deeper");
        }

        @Test
        void aMemberOfALocalClassResolvesThroughItsEnclosingClass() throws Exception {
            assertThat(unique("Journal.Draft#total")).isEqualTo("java.method:com.acme.ledger.Journal.Draft#total()");
        }

        @Test
        void thePre519SpellingIsACheckedAbsenceWithTheClassAsANearMiss() throws Exception {
            JsonNode reply = resolve("com.acme.ledger.Draft");
            assertThat(reply.path("noExactMatch").booleanValue()).isTrue();
            assertThat(reply.path("nearMisses").findValuesAsText("artifactId"))
                    .contains("java.class:com.acme.ledger.Journal.Draft");
        }

        @Test
        void callsIntoAndOutOfTheLocalClassNameItsStoredIds() {
            assertThat(edges(projectRoot, "calls")).contains(
                    "java.method:com.acme.ledger.Journal#post() -> java.method:com.acme.ledger.Journal.Draft#total()",
                    "java.method:com.acme.ledger.Journal.Draft#total() -> java.method:com.acme.ledger.Journal#base()");
            assertThat(ids(projectRoot)).noneMatch(id -> id.contains("com.acme.ledger.Draft")
                    || id.contains("com.acme.ledger.Helper"));
        }
    }

    /** US2 and FR-007 on the java-source plugin alone, through the indexing coordinator. */
    @Nested
    class Indexed {

        @TempDir
        Path tmp;

        private static List<RetrievalPlugin> plugins() {
            return List.of(new JavaSourceRetrievalPlugin());
        }

        @Test
        void aLocalClassAndASameNamedTopLevelClassBothSurviveIndexing() throws Exception {
            Path root = Files.createDirectories(tmp.resolve("p"));
            // Journal sorts before Helper, so before 519 the local class claimed the shared id first.
            write(root, "com/acme/Journal.java", """
                    package com.acme;
                    public class Journal {
                        void post() { class Helper {} }
                    }
                    """);
            write(root, "com/acme/Helper.java", "package com.acme;\npublic class Helper {}\n");
            write(root, "com/acme/Audit.java", "package com.acme;\npublic class Audit extends Helper {}\n");

            IndexingManifest manifest = IncrementalOracleHarness.index(root, plugins());

            assertThat(manifest.diagnostics()).noneMatch(d -> MERGED.equals(d.code()));
            assertThat(ids(root)).contains("java.class:com.acme.Helper", "java.class:com.acme.Journal.Helper");
            assertThat(edges(root, "extends")).contains("java.class:com.acme.Audit -> java.class:com.acme.Helper");
            // The scope rule reads localScopes; it must survive the stored snapshot, not only the extractor's output.
            Artifact local = StreamSupport.stream(snapshot(root).artifacts().spliterator(), false)
                    .filter(a -> "java.class:com.acme.Journal.Helper".equals(a.id())).findFirst().orElseThrow();
            assertThat(local.fields()).containsEntry("localScopes", java.util.List.of("com.acme.Journal"));
        }

        /**
         * A member {@code Outer.Inner} and a local {@code Inner} share an id after 519. The member survives, even
         * though the local type comes first in the file, and the merge is reported, not silent.
         */
        @Test
        void aMemberTypeSurvivesASameNamedLocalTypeInItsOwner() throws Exception {
            Path root = Files.createDirectories(tmp.resolve("p"));
            write(root, "com/acme/Outer.java", """
                    package com.acme;
                    public class Outer {
                        void m() {
                            class Inner { void local() {} }
                        }
                        class Inner { void member() {} }
                    }
                    """);

            IndexingManifest manifest = IncrementalOracleHarness.index(root, plugins());

            assertThat(manifest.diagnostics()).filteredOn(d -> MERGED.equals(d.code()))
                    .anyMatch(d -> d.message().contains("java.class:com.acme.Outer.Inner"));
            Artifact inner = StreamSupport.stream(snapshot(root).artifacts().spliterator(), false)
                    .filter(a -> "java.class:com.acme.Outer.Inner".equals(a.id())).findFirst().orElseThrow();
            assertThat(inner.fields()).doesNotContainKey("localType");
            // Known limit (readout): the local type's members keep the shared type id, so the surviving member type
            // also carries #local(), which it does not declare. The census found no member/local pair of one name in
            // one owner on any of the 7 corpora. Pinned so that dropping those members is a deliberate change.
            assertThat(ids(root)).contains("java.method:com.acme.Outer.Inner#member()",
                    "java.method:com.acme.Outer.Inner#local()");
        }

        @Test
        void anIncrementalEditOfAFileWithLocalTypesEqualsARebuild() throws Exception {
            Path root = Files.createDirectories(tmp.resolve("p"));
            write(root, "com/acme/ledger/Journal.java", JOURNAL);
            write(root, "com/acme/ledger/Audit.java", """
                    package com.acme.ledger;
                    public class Audit {
                        long check() { return new Journal().post(); }
                    }
                    """);
            IncrementalOracleHarness.index(root, plugins());

            write(root, "com/acme/ledger/Journal.java", JOURNAL.replace("long base() {",
                    "void added() {\n    }\n\n    long base() {"));
            IndexingManifest manifest = IncrementalOracleHarness.index(root, plugins());
            assertThat(IncrementalOracleHarness.runType(manifest))
                    .describedAs("a single-file modify must take the incremental path, or this is full versus full")
                    .isEqualTo(RunType.INCREMENTAL_REINDEX);
            IndexCapture incremental = IncrementalOracleHarness.capture(root);

            Path fresh = tmp.resolve("fresh");
            IncrementalOracleHarness.copyTreeExcludingWorkspace(root, fresh);
            new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(), new IndexingManifestStore(),
                    plugins()).index(fresh, true);
            IndexCapture rebuilt = IncrementalOracleHarness.capture(fresh);

            assertThat(incremental.artifactsById().keySet())
                    .contains("java.class:com.acme.ledger.Journal.Draft", "java.class:com.acme.ledger.Journal.Helper",
                            "java.method:com.acme.ledger.Journal#added()");
            assertThat(incremental.artifactsById()).isEqualTo(rebuilt.artifactsById());
            assertThat(incremental.linksByKey()).isEqualTo(rebuilt.linksByKey());
        }
    }
}
