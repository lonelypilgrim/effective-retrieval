package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MyBatisStatementMetadataTest {

    @TempDir
    Path projectRoot;

    @Test
    void singleTableSelectPopulatesSqlTypeAndTablesWithoutLockingKey() throws IOException {
        writeMapper("Single", "Single", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.SingleMapper">
                  <select id="findCustomer">SELECT * FROM customer WHERE id = #{id}</select>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("sqlType", "SELECT");
        assertThat(statement.fields()).containsEntry("tables", List.of("customer"));
        assertThat(statement.fields()).doesNotContainKey("locking");
    }

    @Test
    void multiTableLockedSelectPopulatesAlphabeticalTablesAndForUpdateLocking() throws IOException {
        writeMapper("Locked", "Locked", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.LockedMapper">
                  <select id="lockedRead">SELECT * FROM customer JOIN address ON customer.id = address.cid FOR UPDATE</select>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("sqlType", "SELECT");
        assertThat(statement.fields()).containsEntry("tables", List.of("address", "customer"));
        assertThat(statement.fields()).containsEntry("locking", "FOR UPDATE");
    }

    @Test
    void insertStatementPopulatesInsertSqlTypeAndTargetTable() throws IOException {
        writeMapper("Insert", "Insert", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.InsertMapper">
                  <insert id="addOrder">INSERT INTO orders (id, customer_id) VALUES (#{id}, #{cid})</insert>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("sqlType", "INSERT");
        assertThat(statement.fields()).containsEntry("tables", List.of("orders"));
        assertThat(statement.fields()).doesNotContainKey("locking");
    }

    @Test
    void updateStatementPopulatesUpdateSqlTypeAndTargetTable() throws IOException {
        writeMapper("Update", "Update", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.UpdateMapper">
                  <update id="touchCustomer">UPDATE customer SET last_seen = NOW() WHERE id = #{id}</update>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("sqlType", "UPDATE");
        assertThat(statement.fields()).containsEntry("tables", List.of("customer"));
    }

    @Test
    void deleteStatementPopulatesDeleteSqlTypeAndTargetTable() throws IOException {
        writeMapper("Delete", "Delete", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.DeleteMapper">
                  <delete id="purgeCustomer">DELETE FROM customer WHERE id = #{id}</delete>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("sqlType", "DELETE");
        assertThat(statement.fields()).containsEntry("tables", List.of("customer"));
    }

    @Test
    void forShareLockIsDetectedAndUppercased() throws IOException {
        writeMapper("ForShare", "ForShare", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.ForShareMapper">
                  <select id="forShareRead">SELECT * FROM ledger FOR SHARE</select>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("locking", "FOR SHARE");
        assertThat(statement.fields()).containsEntry("tables", List.of("ledger"));
    }

    @Test
    void lockInShareModeIsDetectedAndUppercased() throws IOException {
        writeMapper("Share", "Share", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.ShareMapper">
                  <select id="sharedRead">select * from invoice lock in share mode</select>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        assertThat(statement.fields()).containsEntry("locking", "LOCK IN SHARE MODE");
    }

    @Test
    void crossExtractorConsistencyHoldsForFieldsTablesAndUsesLinks() throws IOException {
        writeMapper("Multi", "Multi", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.MultiMapper">
                  <select id="findCustomer">SELECT * FROM customer WHERE id = #{id}</select>
                  <select id="lockedRead">SELECT * FROM customer JOIN address ON customer.id = address.cid FOR UPDATE</select>
                  <insert id="addOrder">INSERT INTO orders (id, customer_id) VALUES (#{id}, #{cid})</insert>
                </mapper>
                """);

        List<Artifact> statements = extractStatements();
        List<Link> links = new MyBatisTableLinkExtractor().extract(statements);

        for (Artifact statement : statements) {
            @SuppressWarnings("unchecked")
            List<String> fieldsTables = (List<String>) statement.fields().get("tables");
            Set<String> linkTables = links.stream()
                    .filter(link -> link.sourceId().equals(statement.id()))
                    .map(link -> bareName(link.targetId()))
                    .collect(Collectors.toSet());

            Set<String> fieldsTablesLower = fieldsTables.stream()
                    .map(s -> s.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            Set<String> linkTablesLower = linkTables.stream()
                    .map(s -> s.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toSet());

            assertThat(fieldsTablesLower)
                    .as("fields.tables for %s should equal link target bare names", statement.id())
                    .isEqualTo(linkTablesLower);
        }
    }

    @Test
    void everyStatementCarriesSqlTypeAndTablesEvenWhenLockingAbsent() throws IOException {
        writeMapper("Mixed", "Mixed", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.MixedMapper">
                  <select id="r">SELECT id FROM a</select>
                  <insert id="i">INSERT INTO b (id) VALUES (#{id})</insert>
                  <update id="u">UPDATE c SET x = #{x}</update>
                  <delete id="d">DELETE FROM d</delete>
                </mapper>
                """);

        List<Artifact> statements = extractStatements();
        assertThat(statements).hasSize(4);
        for (Artifact statement : statements) {
            assertThat(statement.fields()).containsKey("sqlType");
            assertThat(statement.fields()).containsKey("tables");
            // Locking only present when actually detected.
            assertThat(statement.fields()).doesNotContainKey("locking");
        }
    }

    @Test
    void dynamicTableSubstitutionYieldsSelectSqlTypeAndEmptyTablesBecauseRegexCannotMatch() throws IOException {
        writeMapper("Dynamic", "Dynamic", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="com.example.DynamicMapper">
                  <select id="dynamicTable">SELECT * FROM ${tableName} WHERE id = #{id}</select>
                </mapper>
                """);

        Artifact statement = extractStatements().get(0);

        // Element is <select> so sqlType is SELECT; tables list is non-null
        // (may be empty since the regex doesn't match ${tableName}).
        assertThat(statement.fields()).containsEntry("sqlType", "SELECT");
        @SuppressWarnings("unchecked")
        List<String> tables = (List<String>) statement.fields().get("tables");
        assertThat(tables).isEmpty();
        assertThat(statement.fields()).doesNotContainKey("locking");
    }

    private static String bareName(String dbTableId) {
        // db.table:catalog=...;schema=...;table=u:CUSTOMER → "CUSTOMER" then lowercase.
        int idx = dbTableId.lastIndexOf("table=");
        if (idx < 0) {
            return dbTableId;
        }
        String tail = dbTableId.substring(idx + "table=".length());
        // Strip leading "u:" or "q:" marker if present.
        if (tail.startsWith("u:") || tail.startsWith("q:")) {
            tail = tail.substring(2);
        }
        return tail;
    }

    private List<Artifact> extractStatements() {
        // Feature 065: extract() now also emits an aggregate mybatis.mapper artifact;
        // these statement-metadata assertions are scoped to mybatis.statement.
        return new MyBatisStatementExtractor().extract(projectRoot).stream()
                .filter(artifact -> "mybatis.statement".equals(artifact.kind()))
                .toList();
    }

    private void writeMapper(String dir, String name, String xml) throws IOException {
        Path target = projectRoot.resolve("src/main/resources/" + dir + "Mapper.xml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, xml);
    }
}
