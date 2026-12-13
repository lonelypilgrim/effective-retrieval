package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 108 US2 (FR-006/FR-011/FR-012, SC-004/SC-005): multi-root {@code <include>} resolution through the
 * {@link LiquibaseChangelogParser}'s {@code CompositeResourceAccessor}, plus the still-unresolvable graceful
 * failure and project-root-first determinism. Hand-authored fixtures only (constitution: no copied tree).
 */
class LiquibaseSearchPathResolutionTest {

    private final LiquibaseChangelogParser parser = new LiquibaseChangelogParser();

    private static final String WRAPPER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog
                xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                    http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
              <include file="org/openmrs/tables.xml"/>
            </databaseChangeLog>
            """;

    private static final String INCLUDED = """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog
                xmlns="http://www.liquibase.org/xml/ns/dbchangelog"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xsi:schemaLocation="http://www.liquibase.org/xml/ns/dbchangelog
                    http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-4.3.xsd">
              <changeSet id="1" author="alice">
                <createTable tableName="global_property"><column name="id" type="int"/></createTable>
              </changeSet>
            </databaseChangeLog>
            """;

    @Test
    void resourceRootRelativeIncludeResolvesViaSearchPath(@TempDir Path root) throws Exception {
        // SETUP: wrapper at api/src/main/resources/master.xml; included file under the SAME resource root,
        // at the include-relative path org/openmrs/tables.xml — resolvable only via searchPath.
        write(root, "api/src/main/resources/master.xml", WRAPPER);
        write(root, "api/src/main/resources/org/openmrs/tables.xml", INCLUDED);
        List<Path> searchRoots = List.of(root.resolve("api/src/main/resources"));

        // ACTION
        LiquibaseChangelogParser.ParseResult result =
                parser.parse(root, "api/src/main/resources/master.xml", searchRoots);

        // VERIFY: parses (no failure), the included changeSet is present, the table is modeled.
        assertThat(result.failed()).isFalse();
        assertThat(result.changelog().changeSets()).hasSize(1);
        ParsedChangelog.ParsedChangeSet changeSet = result.changelog().changeSets().get(0);
        assertThat(changeSet.id()).isEqualTo("1");
        assertThat(changeSet.createTables()).hasSize(1);
        assertThat(changeSet.createTables().get(0).tableName()).isEqualTo("global_property");
    }

    @Test
    void unresolvableIncludeFailsGracefully(@TempDir Path root) throws Exception {
        // SETUP: the wrapper's include is NOT resolvable under the (empty) search path.
        write(root, "api/src/main/resources/master.xml", WRAPPER);
        write(root, "api/src/main/resources/org/openmrs/tables.xml", INCLUDED);

        // ACTION: parse WITHOUT the resource root → the include cannot resolve.
        LiquibaseChangelogParser.ParseResult result =
                parser.parse(root, "api/src/main/resources/master.xml", List.of());

        // VERIFY: graceful failure (the extractor surfaces exactly one liquibase.parse_failure; FR-011).
        assertThat(result.failed()).isTrue();
        assertThat(result.changelog()).isNull();
        assertThat(result.failureReason()).isNotBlank();
    }

    @Test
    void resourceRootResolutionIsByteIdenticalAcrossReruns(@TempDir Path root) throws Exception {
        // SETUP: a resource-root-relative include resolvable under exactly ONE root (the realistic case).
        write(root, "api/src/main/resources/master.xml", WRAPPER);
        write(root, "api/src/main/resources/org/openmrs/tables.xml", INCLUDED);
        List<Path> searchRoots = List.of(root.resolve("api/src/main/resources"));

        // ACTION: parse twice.
        LiquibaseChangelogParser.ParseResult first =
                parser.parse(root, "api/src/main/resources/master.xml", searchRoots);
        LiquibaseChangelogParser.ParseResult second =
                parser.parse(root, "api/src/main/resources/master.xml", searchRoots);

        // VERIFY: both succeed and the modeled changelog is byte-identical across the two parses (FR-012).
        assertThat(first.failed()).isFalse();
        assertThat(second.failed()).isFalse();
        assertThat(modelString(second)).isEqualTo(modelString(first));
        assertThat(first.changelog().changeSets().get(0).createTables().get(0).tableName())
                .isEqualTo("global_property");
    }

    @Test
    void ambiguousIncludeUnderTwoRootsFailsDeterministicallyNotSilently(@TempDir Path root) throws Exception {
        // SETUP: the SAME include path string resolves under BOTH the project root and a resource root with
        // DIFFERENT content. The Liquibase CompositeResourceAccessor refuses to silently pick one — it fails
        // with a "Found 2 files" error. We lock this as deterministic, non-silent behavior: a re-parse yields
        // the same failure (so resolution is never order-dependent guesswork; FR-012 determinism).
        String wrapper = WRAPPER.replace("org/openmrs/tables.xml", "shared/tables.xml");
        write(root, "master.xml", wrapper);
        write(root, "shared/tables.xml", INCLUDED.replace("global_property", "person"));
        write(root, "res/shared/tables.xml", INCLUDED.replace("global_property", "other"));
        List<Path> searchRoots = List.of(root.resolve("res"));

        // ACTION: parse twice.
        LiquibaseChangelogParser.ParseResult first = parser.parse(root, "master.xml", searchRoots);
        LiquibaseChangelogParser.ParseResult second = parser.parse(root, "master.xml", searchRoots);

        // VERIFY: deterministic failure (no silent first-match guess); identical reason across re-runs.
        assertThat(first.failed()).isTrue();
        assertThat(second.failed()).isTrue();
        assertThat(first.failureReason()).contains("Found 2 files");
        assertThat(second.failureReason()).isEqualTo(first.failureReason());
    }

    private static String modelString(LiquibaseChangelogParser.ParseResult result) {
        StringBuilder sb = new StringBuilder();
        for (ParsedChangelog.ParsedChangeSet cs : result.changelog().changeSets()) {
            sb.append(cs.author()).append('|').append(cs.id()).append('|').append(cs.file())
                    .append('|').append(cs.line());
            for (ParsedChangelog.ParsedCreateTable ct : cs.createTables()) {
                sb.append("//").append(ct.tableName()).append('@').append(ct.line());
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
