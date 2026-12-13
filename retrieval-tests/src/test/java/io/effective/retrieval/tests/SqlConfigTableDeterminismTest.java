package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.properties.PropertiesRetrievalPlugin;
import io.effective.retrieval.plugin.properties.SqlConfigTableLinkExtractor;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 288 (T009, INV-3, AC-011) — a fixture whose {@code config.property} values contain NO SQL
 * must be byte-identical to pre-288: wiring {@link SqlConfigTableLinkExtractor} into the already-loaded
 * properties plugin adds zero node/edge/diagnostic when no value is SQL (an empty {@code salvage}
 * Result per property). Oracle scope = the serialized ARTIFACTS + LINKS + DIAGNOSTICS (the 287
 * precedent), NOT plugin-registration metadata.
 */
class SqlConfigTableDeterminismTest {
    @TempDir
    Path projectRoot;

    private IndexingManifest index() {
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(new PropertiesRetrievalPlugin()))
                .index(projectRoot);
    }

    private GraphSnapshot snapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private static List<Artifact> toList(Iterable<Artifact> artifacts) {
        List<Artifact> list = new ArrayList<>();
        artifacts.forEach(list::add);
        return list;
    }

    @Test
    void noConfigSqlValuesYieldNoAdditional288NodesEdgesOrDiagnostics() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/app.properties",
                "app.name=demo\n"
                        + "app.version=1.2.3\n"
                        + "feature.flag=enabled\n"
                        + "db.password=super-secret\n"); // redact-key-matched -> [REDACTED], still not SQL

        IndexingManifest manifest = index();
        GraphSnapshot snapshot = snapshot();

        // Zero db.table artifacts (no config-SQL producer fired).
        assertThat(toList(snapshot.artifacts())).noneMatch(a -> "db.table".equals(a.kind()));
        // Zero reads/writes links sourced from a config.property.
        List<Link> configSqlLinks = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (l.sourceId().startsWith("config.property:")
                    && ("reads".equals(l.type()) || "writes".equals(l.type()))) {
                configSqlLinks.add(l);
            }
        });
        assertThat(configSqlLinks).isEmpty();
        // Zero sqlconfig.* diagnostics anywhere in the run's manifest.
        assertThat(manifest.diagnostics()).noneMatch(d -> d.code().startsWith("sqlconfig."));
    }

    @Test
    void shuffledArtifactSetYieldsIdenticalOrderedConfigSqlLinkList() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/a.properties",
                "db.query.a=SELECT * FROM ALPHA\n");
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/b.properties",
                "db.query.b=SELECT * FROM BETA\n");

        index();
        GraphSnapshot snapshot = snapshot();
        List<Artifact> forwardOrder = toList(snapshot.artifacts());
        List<Artifact> reversedOrder = new ArrayList<>(forwardOrder);
        Collections.reverse(reversedOrder);

        SqlConfigTableLinkExtractor extractor = new SqlConfigTableLinkExtractor();
        List<Link> forward = extractor.extract(linkContext(forwardOrder));
        List<Link> shuffled = extractor.extract(linkContext(reversedOrder));

        assertThat(forward).extracting(Link::id).isEqualTo(shuffled.stream().map(Link::id).toList());
        assertThat(forward).hasSize(2);
    }

    @Test
    void reindexingTheSameConfigSqlCorpusTwiceProducesByteIdenticalArtifactAndLinkIds() throws Exception {
        RuntimeEntrypointFixture.at(projectRoot).writeFile("src/main/resources/opencms.properties",
                "db.query.resources=SELECT id FROM CMS_RESOURCES\n"
                        + "db.audit.log=INSERT INTO CMS_LOG (id) VALUES (1)\n");

        index();
        GraphSnapshot first = snapshot();
        List<String> firstArtifactIds = toList(first.artifacts()).stream().map(Artifact::id).sorted().toList();
        List<String> firstLinkIds = new ArrayList<>();
        first.linksUnboundedScan().forEach(l -> firstLinkIds.add(l.id()));
        Collections.sort(firstLinkIds);

        index(); // re-index the SAME corpus a second time (force a fresh graph rebuild).
        GraphSnapshot second = snapshot();
        List<String> secondArtifactIds = toList(second.artifacts()).stream().map(Artifact::id).sorted().toList();
        List<String> secondLinkIds = new ArrayList<>();
        second.linksUnboundedScan().forEach(l -> secondLinkIds.add(l.id()));
        Collections.sort(secondLinkIds);

        assertThat(secondArtifactIds).isEqualTo(firstArtifactIds);
        assertThat(secondLinkIds).isEqualTo(firstLinkIds);
        // Sanity: the 288 nodes/edges are actually present (not an accidental empty-vs-empty pass).
        assertThat(firstArtifactIds).anyMatch(id -> id.startsWith("db.table:"));
    }

    private LinkContext linkContext(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
