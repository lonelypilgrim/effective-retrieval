package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.SoftAssertions;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 367 — SC-008: the change reaches an index that already exists. <b>Drives</b>, and both of its
 * clauses are red today for DIFFERENT reasons, which is what makes it a driver rather than a tautology:
 * before the bump (T029) the stamped {@code "6"} EQUALS {@code LuceneIndexSchema.VERSION} so no mismatch
 * fires and clause (i) fails; before the widening (T026) no foreign-kind link mints at all so clause
 * (ii) fails.
 *
 * <p><b>Why the fixture stamps the header rather than shelling out to the before-arm jar.</b> The
 * criterion says "starting from an index written by the before-arm jar", but {@code ./mvnw clean verify}
 * — at T031, at T051 and in CI — never has that jar, so a test needing it is not a durable reactor test.
 * A current-code index-then-reopen would be worse than useless: after T026+T029 the FIRST index already
 * carries the foreign link and is already at schema {@code "7"}, so no rebuild is exercised at all and
 * the criterion FALSE-GREENS. Stamping the persisted fact-cache header's {@code indexSchemaVersion} back
 * to the before-arm literal {@code "6"} reproduces the only thing about the before-arm index that
 * {@code IncrementalIndexingPlan} actually reads.
 *
 * <p><b>Both clauses, and neither alone.</b> Clause (ii) alone is the false green named above; clause (i)
 * alone is {@code HttpInvokesSchemaBumpTest}'s job, in a module carrying no plugin dependency. FR-010 and
 * SC-008 stay split across the two.
 *
 * <p>This shape is also the only one under which the sabotage "bump alone, no widening" fails for the
 * right reason: the rebuild DOES fire, clause (i) passes, and the fixture fails because the rebuild
 * reminted nothing — rather than because the extractor never ran.
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class HttpInvokesSchemaBumpIT {

    /** The schema version every index written before feature 367 carries on disk. */
    private static final String PRE_367_VERSION = "6";
    private static final String PROBE_KIND = "acme.rendezvous.probe";
    private static final String PROBE_ROUTE_ID = PROBE_KIND + ":webapp/WEB-INF/routes.xml#/api/probe+get";
    private static final String CLIENT_METHOD_ID = "java.method:com.acme.client.ProbeClient#call(String)";
    private static final String LINK_ID =
            CLIENT_METHOD_ID + ":spring.http.invokes:" + PROBE_ROUTE_ID;

    @TempDir
    Path projectRoot;

    @Test
    void aPre367IndexRebuildsWithoutForceAndAcquiresTheForeignKindRendezvous() throws Exception {
        writeFixture();
        IndexingManifest first = coordinator().index(projectRoot);
        assertThat(first.artifactCount()).isPositive();

        String stampedOver = stampFactCacheSchemaVersionTo(PRE_367_VERSION);

        // The ordinary run: no --force, no operator step.
        IndexingManifest reopened = coordinator().index(projectRoot);
        GraphSnapshot snapshot =
                new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // BOTH clauses are evaluated in one run, softly, because they are red today for DIFFERENT
        // reasons and a hard assertion on the first would hide the second's message. Before the bump the
        // stamped "6" EQUALS the shipped version so no mismatch fires; before the widening no foreign
        // link mints at all. A run that reports only one of those cannot tell the two apart.
        SoftAssertions softly = new SoftAssertions();

        // (i) FR-010: the plan really was a schema-attributed full rebuild, on the EXACT reason string.
        softly.assertThat(stampedOver)
                .as("the first run stamped its own schema version; if that is already the pre-367 "
                        + "literal the stamp is a no-op and NO mismatch can fire — which is exactly the "
                        + "state before the FR-009 bump")
                .isNotEqualTo(PRE_367_VERSION);
        softly.assertThat(reopened.diagnostics().stream()
                        .filter(d -> IndexDiagnosticCodes.INCREMENTAL_FALLBACK.equals(d.code()))
                        .map(d -> d.details().get("reason"))
                        .toList())
                .as("no incremental-fallback naming the schema means the reopen took a path that never "
                        + "rebuilt for the stamped header")
                .containsExactly("index_schema_mismatch");

        // (ii) SC-008: and the rebuilt index really carries the widened rendezvous, on the exact link id
        // and the exact target kind. A rebuild that reminted nothing passes (i) and fails here — which is
        // the only shape under which the "bump alone, no widening" sabotage tests R-5 rather than testing
        // that the extractor never ran.
        softly.assertThat(snapshot.artifact(PROBE_ROUTE_ID).map(Artifact::kind))
                .as("the foreign producer minted no %s, or minted it under another kind; that is a "
                        + "FIXTURE fault, not evidence about the rendezvous", PROBE_ROUTE_ID)
                .contains(PROBE_KIND);
        softly.assertThat(java.util.stream.StreamSupport
                        .stream(snapshot.linksTo(PROBE_ROUTE_ID).spliterator(), false)
                        .filter(link -> "spring.http.invokes".equals(link.type()))
                        .map(Link::id)
                        .toList())
                .as("the reopened index must carry the foreign-kind rendezvous on its exact link id")
                .containsExactly(LINK_ID);

        softly.assertAll();
    }

    // ===== harness =====

    /**
     * Rewrites the persisted fact-cache header's {@code indexSchemaVersion} to the before-arm literal,
     * leaving every other cached fact untouched — {@code IncrementalIndexingPlan:130} compares exactly
     * that field, so this is the whole of what a before-arm index looks like to the plan.
     *
     * @return the version the first run had actually stamped, so the caller can assert the stamp was
     *         not a no-op rather than discovering silently that no mismatch could ever fire
     */
    private String stampFactCacheSchemaVersionTo(String version) throws java.io.IOException {
        Path workspace = IndexingCoordinator.workspacePath(projectRoot);
        Optional<FileFactCache.CacheContents> loaded = FileFactCache.load(workspace);
        assertThat(loaded).as("the first run must have written a fact cache to stamp").isPresent();
        FileFactCache.CacheContents cache = loaded.get();
        FileFactCache.CacheHeader header = cache.header();
        FileFactCache.save(workspace, new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(header.cacheSchemaVersion(), version,
                        header.activePluginIds(), header.profileInputHash(), header.ownerGenerationId()),
                cache.entries(), cache.resolutionKeyIndex(), cache.boundedLinkTypes(),
                cache.unsafePluginSnapshots(), cache.committedContentFingerprints(),
                cache.committedSnapshotSignature(), cache.clusteringProjectionSignature()));
        // This fixture models the schema gate with a cache whose owner and length still verify.
        // Otherwise 403 rejects the modified cache before consulting its schema stamp.
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var receipt = workspace.resolve("index-publication.json");
        var publication = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(receipt.toFile());
        publication.put("cacheBytes", Files.size(FileFactCache.cachePath(workspace)));
        mapper.writeValue(receipt.toFile(), publication);
        return header.indexSchemaVersion();
    }

    /** The REAL, ServiceLoader-discovered plugin set — the shipped configuration. */
    private static IndexingCoordinator coordinator() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        assertThat(plugins).extracting(RetrievalPlugin::descriptor)
                .extracting(descriptor -> descriptor.id())
                .contains("spring-beans", "entrypoint-xml", "java-source");
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/acme/client/ProbeClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class ProbeClient {

                  private static final String PROBE_PATH = "/api/probe";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PROBE_PATH, String.class);
                  }
                }
                """);
        write("src/main/java/com/acme/probe/ProbeHandler.java", """
                package com.acme.probe;

                public class ProbeHandler {
                  public String probe() { return "probe"; }
                }
                """);
        write("webapp/WEB-INF/routes.xml", """
                <site-conf xmlns="http://ofbiz.apache.org/Site-Conf">
                  <request-map uri="/api/probe" method="get">
                    <event type="java" path="com.acme.probe.ProbeHandler" invoke="probe"/>
                  </request-map>
                </site-conf>
                """);
        write("retrieval-profile.yml", """
                pluginSettings:
                  entrypoint-xml:
                    rules:
                      - name: acme.routes
                        kind: acme.rendezvous.probe
                        files: ["**/WEB-INF/routes.xml"]
                        element: request-map
                        idAttributes: [uri, method]
                        urlAttribute: uri
                        handler:
                          childElement: event
                          where: { type: java }
                          classAttribute: path
                          methodAttribute: invoke
                """);
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
