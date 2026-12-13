package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisDoctypeRuntimeIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void runtimeIndexingExtractsStandardDoctypeMapperFromMavenModuleResourceRoot() throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        fixture.writeFile("pom.xml", pom("sample-data"));
        fixture.writeFile("sample-data/pom.xml", pom());
        fixture.writeFile("sample-data/src/main/resources/mappers/SampleMapper.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="sample.SampleMapper">
                  <select id="findOrder">
                    SELECT ID FROM SALES.ORDERS WHERE ID = #{id}
                  </select>
                </mapper>
                """);

        // Feature 247: the MyBatis plugin is now the persistence sink — it mints the db.table node for
        // the salvaged SALES.ORDERS in the artifact phase, so the reads link's endpoint IS registered
        // and the link is no longer dropped as dangling (it survives in the snapshot).
        IndexingManifest manifest = new IndexingCoordinator(
                new LuceneArtifactSearch(),
                new GraphSnapshotStore(),
                new IndexingManifestStore(),
                List.of(new MyBatisRetrievalPlugin())).index(projectRoot);

        assertThat(manifest.artifactCount()).isEqualTo(3);
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(
                Map.of("mybatis.statement", 1, "mybatis.mapper", 1, "db.table", 1));
        assertThat(manifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("maven-inferred", 1));
        assertThat(manifest.profileRoots()).containsEntry("resource.main",
                List.of("sample-data/src/main/resources"));
        assertThat(manifest.diagnostics()).extracting(diagnostic -> diagnostic.code())
                .containsExactly(
                        "profile.source_root_inferred",
                        // Feature 157 (FR-010): a first index has no fact cache → full rebuild via the
                        // named index.incremental_fallback INFO (reason=no_cache).
                        "index.incremental_fallback",
                        // Feature 060 C4: the mybatis plugin now emits class.implements_statement
                        // links from java.class:<namespace> → mybatis.statement. This fixture has
                        // no java.class for the mapper's namespace (sample.SampleMapper), so the
                        // bridge falls to the INFO mybatis.class_unresolved diagnostic per R8.
                        "mybatis.class_unresolved",
                        "role.classification_unknown",
                        "role.classification_unknown",
                        // Feature 065: the additive mybatis.mapper aggregate artifact also
                        // lacks a role classifier, so it contributes one more unknown.
                        "role.classification_unknown",
                        // Feature 247: the minted db.table sink node also lacks a role classifier.
                        "role.classification_unknown");
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // Feature 173 (lever a byte-identity): the snapshot body is serialized in a CANONICAL id order
        // (sorted by Artifact::id), so the on-disk order is a pure function of the union content and is
        // byte-identical between a full rebuild and an incremental run. "mybatis.mapper:..." sorts before
        // "mybatis.statement:..." alphabetically.
        // Feature 247: db.table:...ORDERS is now minted and sorts first ("d" < "m") in the canonical id
        // order alongside the mapper + statement.
        assertThat(snapshot.artifacts()).extracting(Artifact::id)
                .containsExactly("db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS",
                        "mybatis.mapper:sample.SampleMapper",
                        "mybatis.statement:sample.SampleMapper.findOrder");
        // Feature 247: the reads link now resolves to the minted node — it is retained, not dropped.
        assertThat(snapshot.linksUnboundedScan()).extracting(io.effective.retrieval.core.api.model.Link::type,
                        io.effective.retrieval.core.api.model.Link::targetId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("reads",
                        "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS"));
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

}
