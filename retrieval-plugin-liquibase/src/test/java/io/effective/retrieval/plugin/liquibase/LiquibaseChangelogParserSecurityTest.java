package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 106 FR-013 / SC-005: the Option-A go/no-go proof. Hand-authored fixtures only (constitution
 * aggregate-only validation evidence; no copied external source).
 *
 * <p>Part (a): a representative changelog with {@code <include>} composition parses offline and yields the
 * exact changeSets/createTable we model. Part (b): a changelog with an external DTD entity (XXE) FAILS under
 * secure parsing rather than resolving it over the network.
 */
class LiquibaseChangelogParserSecurityTest {

    private final LiquibaseChangelogParser parser = new LiquibaseChangelogParser();

    @Test
    void parsesIncludeComposedChangelogOfflineWithExactModel(@TempDir Path projectRoot) throws Exception {
        // SETUP: a master changelog that includes a child defining one table in one changeSet.
        write(projectRoot, "db/master.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <include file="db/tables.xml"/>
                </databaseChangeLog>
                """);
        write(projectRoot, "db/tables.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <changeSet id="1" author="alice">
                    <createTable tableName="patient_identifier">
                      <column name="patient_identifier_id" type="int"/>
                      <column name="identifier" type="varchar(255)"/>
                    </createTable>
                  </changeSet>
                </databaseChangeLog>
                """);

        // ACTION
        LiquibaseChangelogParser.ParseResult result = parser.parse(projectRoot, "db/master.xml");

        // VERIFY: parsed offline, include resolved, exact model.
        assertThat(result.failed()).isFalse();
        assertThat(result.changelog().changeSets()).hasSize(1);
        ParsedChangelog.ParsedChangeSet changeSet = result.changelog().changeSets().get(0);
        assertThat(changeSet.author()).isEqualTo("alice");
        assertThat(changeSet.id()).isEqualTo("1");
        assertThat(changeSet.file()).isEqualTo("db/tables.xml");
        assertThat(changeSet.createTables()).hasSize(1);
        ParsedChangelog.ParsedCreateTable createTable = changeSet.createTables().get(0);
        assertThat(createTable.tableName()).isEqualTo("patient_identifier");
        assertThat(createTable.columnCount()).isEqualTo(2);
        // Evidence line is resolved from the defining file (db/tables.xml), not the master.
        assertThat(createTable.line()).isEqualTo(8);
        assertThat(changeSet.line()).isEqualTo(7);
    }

    @Test
    void externalEntityChangelogFailsUnderSecureParsing(@TempDir Path projectRoot) throws Exception {
        // SETUP: an XXE changelog referencing an external SYSTEM entity in an attribute value.
        write(projectRoot, "db/evil.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE databaseChangeLog [
                  <!ENTITY xxe SYSTEM "http://169.254.169.254/latest/meta-data/">
                ]>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <changeSet id="evil" author="mallory">
                    <createTable tableName="&xxe;"><column name="c" type="int"/></createTable>
                  </changeSet>
                </databaseChangeLog>
                """);

        // ACTION
        LiquibaseChangelogParser.ParseResult result = parser.parse(projectRoot, "db/evil.xml");

        // VERIFY: secure parsing rejected the external entity (no network resolution); no model produced.
        assertThat(result.failed()).isTrue();
        assertThat(result.changelog()).isNull();
        assertThat(result.failureReason()).containsIgnoringCase("external entity");
    }

    @Test
    void externalEntityChangelogStillFailsUnderMultiRootAccessor(@TempDir Path projectRoot) throws Exception {
        // SETUP (Feature 108 TQ-007/SC-006): the SAME XXE fixture, but parsed with a NON-EMPTY searchPath so
        // the multi-root CompositeResourceAccessor path is exercised. The no-network guarantee MUST hold —
        // adding read roots does not relax SECURE_PARSING.
        write(projectRoot, "api/src/main/resources/evil.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE databaseChangeLog [
                  <!ENTITY xxe SYSTEM "http://169.254.169.254/latest/meta-data/">
                ]>
                <databaseChangeLog
                    xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                    xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                        http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
                  <changeSet id="evil" author="mallory">
                    <createTable tableName="&xxe;"><column name="c" type="int"/></createTable>
                  </changeSet>
                </databaseChangeLog>
                """);
        List<Path> searchRoots = List.of(projectRoot.resolve("api/src/main/resources"));

        // ACTION: parse through the multi-root accessor.
        LiquibaseChangelogParser.ParseResult result =
                parser.parse(projectRoot, "api/src/main/resources/evil.xml", searchRoots);

        // VERIFY: secure parsing rejected the external entity even under the composite accessor.
        assertThat(result.failed()).isTrue();
        assertThat(result.changelog()).isNull();
        assertThat(result.failureReason()).containsIgnoringCase("external entity");
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
