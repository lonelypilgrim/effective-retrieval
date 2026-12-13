package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.tests.RuntimeEntrypointFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T039, O2-HARD/A9/R11/FR-019) — re-verify ALL FIVE rules on a FRESHLY-INDEXED corpus built by
 * the REAL plugin extractors (java-source + mybatis + spring-beans + liquibase). This is the strongest
 * string-drift guard: the namespaced facts the rules read are produced by the actual extractors, not a
 * hand-built snapshot. Validates ≥2 framework idioms (MyBatis by-name binding AND Spring-XML class wiring AND
 * Liquibase migrated table) plus the @Generated guardrail (FR-019). Observed instance counts are recorded in
 * {@code specs/166-negative-constraints/ANALYSIS.md}.
 */
class NegativeConstraintsRealCorpusTest {

    @TempDir
    Path projectRoot;

    private GraphSnapshot indexAndLoad(RuntimeEntrypointFixture fixture) {
        // O2 fidelity: ServiceLoader-load the FULL plugin set (the real production pipeline), so every
        // producing extractor + cross-plugin convergence (e.g. db.table) runs exactly as in production.
        List<io.effective.retrieval.core.api.plugin.RetrievalPlugin> plugins =
                java.util.ServiceLoader.load(io.effective.retrieval.core.api.plugin.RetrievalPlugin.class)
                        .stream().map(java.util.ServiceLoader.Provider::get).toList();
        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        assertThat(manifest.artifactCount()).isPositive();
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private static String findId(GraphSnapshot snapshot, String kind, String nameSuffix) {
        for (Artifact a : snapshot.artifacts()) {
            if (kind.equals(a.kind()) && (a.name().equals(nameSuffix) || a.id().endsWith(nameSuffix))) {
                return a.id();
            }
        }
        return null;
    }

    private static String firstOfKind(GraphSnapshot snapshot, String kind) {
        for (Artifact a : snapshot.artifacts()) {
            if (kind.equals(a.kind())) {
                return a.id();
            }
        }
        return null;
    }

    private static NegativeConstraintsBlock compose(GraphSnapshot snapshot, String subjectId) {
        Artifact subject = snapshot.artifact(subjectId).orElseThrow(
                () -> new IllegalStateException("subject not indexed: " + subjectId));
        return new NegativeConstraintsReadModel()
                .compose(snapshot, subject, NegativeConstraintsConfig.DEFAULT, null, new ArrayList<>());
    }

    private static List<String> codes(NegativeConstraintsBlock block) {
        return block.constraints().stream().map(NegativeConstraint::code).toList();
    }

    @Test
    void allFiveRulesFireOnAFreshlyIndexedRealCorpus() throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        // ---- MyBatis mapper interface + XML statement (by-name binding) ----
        fixture.writeFile("src/main/java/com/acme/UserMapper.java", """
                package com.acme;
                public interface UserMapper {
                    Object selectActiveUsers(int id);
                    void unrelatedHelper();
                }
                """);
        fixture.writeFile("src/main/resources/mappers/UserMapper.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.acme.UserMapper">
                  <select id="selectActiveUsers">SELECT * FROM USERS WHERE ID = #{id}</select>
                </mapper>
                """);
        // ---- Spring XML bean wiring a class by FQN ----
        fixture.writeFile("src/main/java/com/acme/UserService.java", """
                package com.acme;
                public class UserService { public void run() {} }
                """);
        fixture.writeFile("src/main/resources/beans.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="userService" class="com.acme.UserService"/>
                </beans>
                """);
        // ---- Liquibase changeset creating a table (entry-point changelog at the project-root db/ dir) ----
        fixture.writeFile("db/changelog.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <changeSet id="1" author="acme">
                    <createTable tableName="orders"><column name="id" type="int"/></createTable>
                  </changeSet>
                </databaseChangeLog>
                """);
        // ---- @Generated class ----
        fixture.writeFile("src/main/java/com/acme/GenStub.java", """
                package com.acme;
                @javax.annotation.processing.Generated("tool")
                public class GenStub { public void noop() {} }
                """);

        GraphSnapshot snapshot = indexAndLoad(fixture);

        Map<String, Integer> observed = new TreeMap<>();

        // DO_NOT_RENAME + DO_NOT_CHANGE_SIGNATURE on the bound method.
        String boundMethod = findId(snapshot, "java.method", "selectActiveUsers");
        assertThat(boundMethod).as("bound mapper method indexed").isNotNull();
        NegativeConstraintsBlock methodBlock = compose(snapshot, boundMethod);
        assertThat(codes(methodBlock))
                .contains(NegativeConstraintCodes.DO_NOT_RENAME,
                        NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE);
        record(observed, methodBlock);

        // DO_NOT_CHANGE_SIGNATURE-only on the non-statement-named sibling (Q4 over-fire, real corpus).
        String siblingMethod = findId(snapshot, "java.method", "unrelatedHelper");
        assertThat(siblingMethod).isNotNull();
        NegativeConstraintsBlock siblingBlock = compose(snapshot, siblingMethod);
        assertThat(codes(siblingBlock))
                .contains(NegativeConstraintCodes.DO_NOT_CHANGE_SIGNATURE)
                .doesNotContain(NegativeConstraintCodes.DO_NOT_RENAME);
        record(observed, siblingBlock);

        // DO_NOT_MOVE_CLASS on the XML-wired class.
        String wiredClass = findId(snapshot, "java.class", "UserService");
        assertThat(wiredClass).isNotNull();
        NegativeConstraintsBlock classBlock = compose(snapshot, wiredClass);
        assertThat(codes(classBlock)).contains(NegativeConstraintCodes.DO_NOT_MOVE_CLASS);
        record(observed, classBlock);

        // DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION on the migrated table (name normalized to upper-case ORDERS).
        String table = firstOfKind(snapshot, "db.table");
        assertThat(table).as("migrated table indexed").isNotNull();
        NegativeConstraintsBlock tableBlock = compose(snapshot, table);
        assertThat(codes(tableBlock))
                .contains(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION);
        record(observed, tableBlock);

        // DO_NOT_EDIT_GENERATED on the @Generated class.
        String genClass = findId(snapshot, "java.class", "GenStub");
        assertThat(genClass).isNotNull();
        NegativeConstraintsBlock genBlock = compose(snapshot, genClass);
        assertThat(codes(genBlock)).contains(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED);
        record(observed, genBlock);

        // Record observed instance counts to the deterministic audit location (T039 pinned destination).
        writeAnalysis(observed);
    }

    private static void record(Map<String, Integer> observed, NegativeConstraintsBlock block) {
        for (String code : block.constraints().stream().map(NegativeConstraint::code).toList()) {
            observed.merge(code, 1, Integer::sum);
        }
    }

    /**
     * I-3: write the observed instance counts to a HERMETIC, gitignored {@code target/} artifact (NOT the
     * tracked {@code specs/} tree, which this appended to on every run and dirtied git). The audit value is
     * preserved; the assertions above are the load-bearing gate.
     */
    private void writeAnalysis(Map<String, Integer> observed) throws Exception {
        Path target = Path.of("target", "negative-constraints").toAbsolutePath();
        Files.createDirectories(target);
        Path file = target.resolve("real-corpus-observed-counts.md");
        Map<String, Integer> sorted = new LinkedHashMap<>(new TreeMap<>(observed));
        StringBuilder out = new StringBuilder();
        out.append("# Feature 166 real-corpus observed instance counts (")
                .append(java.time.LocalDate.now()).append(")\n\n");
        out.append("Freshly indexed via real plugins (java-source + mybatis + spring-beans + liquibase):\n\n");
        sorted.forEach((code, count) -> out.append("- `").append(code).append("`: ").append(count).append('\n'));
        Files.writeString(file, out.toString());
    }
}
