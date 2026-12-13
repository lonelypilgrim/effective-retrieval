package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness;
import io.effective.retrieval.tests.incremental.IncrementalOracleHarness.RunType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 522 (FR-007, TQ-004, User Story 3; plan R2) — after each edit, an incremental run of the real
 * coordinator yields the same {@code feign.http.invokes} links AND the same {@code feign.*} diagnostics as a
 * fresh index of the same tree, whichever side's file changed.
 *
 * <p>Each step ASSERTS the coordinator's decision (pre-impl gate r1): a single-file modify must take the
 * incremental path, or an incremental-vs-fresh comparison is two full rebuilds and proves nothing about
 * FR-007. A file add or delete is a full rebuild with {@code unsupported_edit_class}, and is still compared.
 *
 * <p>Each step also pins the EXPECTED link and diagnostic set on the fresh side, so empty == empty (the merge
 * base, where nothing is minted) fails.
 */
class FeignRequestLineIncrementalTest {

    private static final String RESOURCE = "src/main/java/com/acme/api/RunReportsResource.java";
    private static final String LEGACY = "src/main/java/com/acme/legacy/LegacyClientsResource.java";
    private static final String CLIENT = "src/main/java/com/acme/client/ReportsApi.java";

    private static final String RUN_REPORT = "java.method:com.acme.client.ReportsApi#runReport(String)";
    private static final String CREATE_CLIENT = "java.method:com.acme.client.ReportsApi#createClient(String)";

    private static final String MATCHING_LINE = "@RequestLine(\"GET /v1/runreports/{reportName}\")";
    private static final String NON_MATCHING_LINE = "@RequestLine(\"GET /v1/runreports/{reportName}/extra\")";
    private static final String NON_LITERAL_METHOD = """
              @RequestLine("GET " + BASE + "/{reportName}")
              String concatenated(@Param("reportName") String reportName);
            """;

    @TempDir
    Path work;

    // Kills TQ-005 plant 11 (stale links across incremental runs); evidence/sabotage.txt.
    @Test
    void everyEditMatchesAFreshIndexOnLinksAndDiagnostics() throws IOException {
        Path a = work.resolve("incremental");
        seed(a);
        IndexingCoordinator incremental = coordinator();
        incremental.index(a);

        // Step 1 — the CLIENT's path stops matching: its link goes.
        IndexingManifest run = editAndRun(incremental, a, CLIENT, MATCHING_LINE, NON_MATCHING_LINE);
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        Fresh fresh = compare(a, "s1");
        assertThat(fresh.linkPairs()).containsExactly(CREATE_CLIENT + " -> com.acme.api.ClientsResource");
        assertThat(fresh.diagnostics()).containsExactly(notLiteral());

        // Step 2 — the CLIENT's path matches again: the link returns.
        run = editAndRun(incremental, a, CLIENT, NON_MATCHING_LINE, MATCHING_LINE);
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        fresh = compare(a, "s2");
        assertThat(fresh.linkPairs()).containsExactly(
                CREATE_CLIENT + " -> com.acme.api.ClientsResource",
                RUN_REPORT + " -> com.acme.api.RunReportsResource");

        // Step 3 — the RESOURCE moves while the client file is untouched: the client's link must go.
        run = editAndRun(incremental, a, RESOURCE, "@Path(\"/v1/runreports\")", "@Path(\"/v2/runreports\")");
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        fresh = compare(a, "s3");
        assertThat(fresh.linkPairs()).containsExactly(CREATE_CLIENT + " -> com.acme.api.ClientsResource");

        // Step 3b (US3-2) — the RESOURCE gains the route back by a single-file modify: the client's link returns
        // on the INCREMENTAL path, with the client file still untouched.
        run = editAndRun(incremental, a, RESOURCE, "@Path(\"/v2/runreports\")", "@Path(\"/v1/runreports\")");
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        fresh = compare(a, "s3b");
        assertThat(fresh.linkPairs()).containsExactly(
                CREATE_CLIENT + " -> com.acme.api.ClientsResource",
                RUN_REPORT + " -> com.acme.api.RunReportsResource");

        // Step 4 — a second resource on the POST route is ADDED: two links and one ambiguity WARN.
        write(a, LEGACY, legacyResource());
        run = incremental.index(a);
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(fallbackReason(run)).isEqualTo("unsupported_edit_class");
        fresh = compare(a, "s4");
        assertThat(fresh.linkPairs()).containsExactly(
                CREATE_CLIENT + " -> com.acme.api.ClientsResource",
                CREATE_CLIENT + " -> com.acme.legacy.LegacyClientsResource",
                RUN_REPORT + " -> com.acme.api.RunReportsResource");
        assertThat(fresh.diagnostics()).containsExactly(ambiguous(), notLiteral());

        // Step 5 — that resource is DELETED: the WARN goes with it.
        Files.delete(a.resolve(LEGACY));
        run = incremental.index(a);
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_FALLBACK);
        assertThat(fallbackReason(run)).isEqualTo("unsupported_edit_class");
        fresh = compare(a, "s5");
        assertThat(fresh.diagnostics()).containsExactly(notLiteral());

        // Step 6 — the non-literal line is deleted from the client: the INFO goes.
        run = editAndRun(incremental, a, CLIENT, NON_LITERAL_METHOD, "");
        assertThat(IncrementalOracleHarness.runType(run)).isEqualTo(RunType.INCREMENTAL_REINDEX);
        fresh = compare(a, "s6");
        assertThat(fresh.diagnostics()).isEmpty();
        assertThat(fresh.linkPairs()).containsExactly(
                CREATE_CLIENT + " -> com.acme.api.ClientsResource",
                RUN_REPORT + " -> com.acme.api.RunReportsResource");
    }

    // ===== the comparison =====

    /** What a fresh index of a copy of {@code a} produced, after asserting {@code a}'s incremental state equals it. */
    private record Fresh(List<String> linkPairs, List<String> diagnostics) {
    }

    private Fresh compare(Path a, String step) throws IOException {
        Path b = work.resolve("fresh-" + step);
        copySources(a, b);
        coordinator().index(b);

        GraphSnapshot incrementalSnapshot = snapshot(a);
        GraphSnapshot freshSnapshot = snapshot(b);
        assertThat(feignLinks(incrementalSnapshot)).as(step + ": feign.http.invokes, incremental vs fresh")
                .isEqualTo(feignLinks(freshSnapshot));
        assertThat(feignDiagnostics(a)).as(step + ": feign.* diagnostics, incremental vs fresh")
                .isEqualTo(feignDiagnostics(b));
        return new Fresh(linkPairs(freshSnapshot), feignDiagnostics(b));
    }

    /** Each link with the generation id masked, evidence kept in order (the 462 rule). */
    private static List<String> feignLinks(GraphSnapshot snapshot) {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(link -> "feign.http.invokes".equals(link.type()))
                .map(link -> link.id() + "|" + link.confidence() + "|" + link.reason() + "|" + link.fields()
                        + "|" + link.producer() + "|" + link.evidence())
                .sorted()
                .toList();
    }

    /** {@code source -> handlerType} of each feign link's endpoint, sorted. */
    private static List<String> linkPairs(GraphSnapshot snapshot) {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(link -> "feign.http.invokes".equals(link.type()))
                .map(link -> link.sourceId() + " -> " + snapshot.artifact(link.targetId())
                        .map(Artifact::fields).map(f -> f.get("handlerType")).orElse("?"))
                .sorted()
                .toList();
    }

    /** The spring-beans {@code feign.*} diagnostics from the persisted manifest: code, location, details. */
    private static List<String> feignDiagnostics(Path root) {
        IndexingManifest manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root))
                .orElseThrow();
        TreeSet<String> out = new TreeSet<>();
        for (PluginStatus status : manifest.pluginStatuses()) {
            for (Diagnostic d : status.diagnostics()) {
                if (d.code().startsWith("feign.")) {
                    out.add(d.code() + "|" + d.sourceLocation() + "|" + d.details().get("sourceId")
                            + "|" + d.details().get("method"));
                }
            }
        }
        return new ArrayList<>(out);
    }

    private static String ambiguous() {
        return "feign.http.invokes_ambiguous|" + CLIENT + "|" + CREATE_CLIENT + "|null";
    }

    private static String notLiteral() {
        return "feign.request_line_not_literal|" + CLIENT + "|null|com.acme.client.ReportsApi#concatenated";
    }

    private static String fallbackReason(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.INCREMENTAL_FALLBACK.equals(d.code()))
                .map(d -> String.valueOf(d.details().get("reason")))
                .findFirst().orElse("<none>");
    }

    // ===== fixture =====

    private static void seed(Path root) throws IOException {
        write(root, "pom.xml", "<project><modelVersion>4.0.0</modelVersion><groupId>ex</groupId>"
                + "<artifactId>feign</artifactId><version>1</version></project>\n");
        write(root, RESOURCE, """
                package com.acme.api;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.PathParam;

                @Path("/v1/runreports")
                public class RunReportsResource {
                  @GET
                  @Path("{reportName}")
                  public String runReport(@PathParam("reportName") String name) {
                    return name;
                  }
                }
                """);
        write(root, "src/main/java/com/acme/api/ClientsResource.java", """
                package com.acme.api;

                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.Path;

                @Path("/v1/clients")
                public class ClientsResource {
                  @POST
                  public String create(String body) {
                    return body;
                  }
                }
                """);
        write(root, CLIENT, """
                package com.acme.client;

                import feign.Param;
                import feign.RequestLine;

                public interface ReportsApi {

                  String BASE = "/v1/runreports";

                  @RequestLine("GET /v1/runreports/{reportName}")
                  String runReport(@Param("reportName") String reportName);

                  @RequestLine("POST /v1/clients")
                  String createClient(String body);

                """ + NON_LITERAL_METHOD + """
                }
                """);
    }

    private static String legacyResource() {
        return """
                package com.acme.legacy;

                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.Path;

                @Path("/v1/clients")
                public class LegacyClientsResource {
                  @POST
                  public String create(String body) {
                    return body;
                  }
                }
                """;
    }

    private static IndexingManifest editAndRun(IndexingCoordinator coordinator, Path root, String relative,
            String from, String to) throws IOException {
        Path file = root.resolve(relative);
        String before = Files.readString(file, StandardCharsets.UTF_8);
        assertThat(before).as("the edit anchor must be present in " + relative).contains(from);
        Files.writeString(file, before.replace(from, to), StandardCharsets.UTF_8);
        return coordinator.index(root);
    }

    private static IndexingCoordinator coordinator() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
    }

    private static GraphSnapshot snapshot(Path root) {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static void copySources(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            files.filter(Files::isRegularFile)
                    .filter(p -> !from.relativize(p).toString().startsWith(".effective-retrieval"))
                    .forEach(p -> {
                        try {
                            Path target = to.resolve(from.relativize(p).toString());
                            Files.createDirectories(target.getParent());
                            Files.copy(p, target);
                        } catch (IOException ex) {
                            throw new UncheckedIOException(ex);
                        }
                    });
        }
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
