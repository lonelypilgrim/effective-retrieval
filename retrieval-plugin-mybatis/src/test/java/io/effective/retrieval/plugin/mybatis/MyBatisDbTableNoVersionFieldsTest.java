package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 247 — US4 / C9 (mirror jpa {@code DbTableNoVersionFieldsTest}). A MyBatis-minted
 * {@code db.table} artifact carries NONE of {@code versionBand}/{@code versionConfidence}/
 * {@code frameworkDecisionId} (INV-3), so it never enters the band-conflict path and converges
 * cleanly with sql-schema/jpa table artifacts via exact-id dedup.
 */
class MyBatisDbTableNoVersionFieldsTest {

    @Test
    void mintedDbTableHasNoVersionFields() {
        Artifact statement = statement();

        Artifact table = MyBatisTableArtifactFactory.tablesFromStatements(List.of(statement)).getFirst();

        assertThat(table.kind()).isEqualTo("db.table");
        assertThat(table.fields())
                .doesNotContainKeys("versionBand", "versionConfidence", "frameworkDecisionId");
    }

    private static Artifact statement() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sql", "insert into account (id) values (#{id})");
        fields.put("statementKind", "insert");
        Evidence evidence = new Evidence("mybatis", "src/main/resources/AccountMapper.xml", 1, 1,
                "insert into account", "Mapper statement", Confidence.EXACT);
        return new Artifact("mybatis.statement:AccountMapper.create", "mybatis.statement", "root", "create",
                "AccountMapper.create", "Mapper statement create", "insert into account",
                "src/main/resources/AccountMapper.xml", Map.copyOf(fields), "mybatis", "artifacts-1",
                List.of(evidence));
    }
}
