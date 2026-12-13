package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.tests.chain.ChainFixtureLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginArtifactIdContractTest {
    private static final String CONTRACT_DOC = "tests/fixtures/public-inputs/contracts/artifact-id-and-edge-direction.md";

    @TempDir
    Path projectRoot;

    @Test
    void liquibaseChangesetIdIncludesAuthorIdAndSourceFile() throws Exception {
        GraphSnapshot snapshot = ContractFixture.indexCrossPluginFixture(projectRoot, ContractFixture.plugins());

        Artifact changeset = snapshot.artifact("liquibase.changeset:alice:1:db/changelog.xml")
                .orElseThrow(() -> new AssertionError("fixture changeset must be indexed"));

        assertThat(changeset.kind()).isEqualTo("liquibase.changeset");
        assertThat(changeset.producer()).isEqualTo("liquibase");
        assertThat(changeset.sourceLocation()).isEqualTo("db/changelog.xml");
        assertThat(changeset.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.sourcePath()).isEqualTo("db/changelog.xml"));
    }

    @Test
    void xmlBackedFixtureIdsUseSourcePathLineAndNamespaceBoundaries() {
        ChainFixtureLoader.Loaded loaded = ChainFixtureLoader.loadInto(projectRoot);
        ChainFixtureLoader.ChainConstants ids = loaded.constants();

        assertThat(ids.strutsActionWorkspace())
                .isEqualTo("struts.action:src/main/resources/struts-config.xml:9");
        assertThat(ids.stmtGetDocuments())
                .isEqualTo("mybatis.statement:com.example.chain.DocumentDao.getDocuments");
        assertThat(ids.stmtMarkRead())
                .isEqualTo("mybatis.statement:com.example.chain.DocumentDao.markRead");
        assertThat(ids.templateWorkspace())
                .isEqualTo("ftl.template:src/main/webapp/WEB-INF/ftl/workspace.ftl");

        assertKindAndSource(loaded, ids.strutsActionWorkspace(), "struts.action",
                "src/main/resources/struts-config.xml");
        assertKindAndSource(loaded, ids.stmtGetDocuments(), "mybatis.statement",
                "src/main/resources/mappers/DocumentMapper.xml");
        assertKindAndSource(loaded, ids.stmtMarkRead(), "mybatis.statement",
                "src/main/resources/mappers/DocumentMapper.xml");
        assertKindAndSource(loaded, ids.templateWorkspace(), "ftl.template",
                "src/main/webapp/WEB-INF/ftl/workspace.ftl");
    }

    @Test
    void publicContractDocumentMatchesExecutableIdExamplesByteForByte() throws IOException {
        String doc = Files.readString(contractDocPath());

        assertThat(artifactExampleIds(doc)).containsExactly(
                "java.class:com.acme.OrderService",
                "java.method:com.acme.OrderService#save(java.lang.String)",
                "java.constructor:com.acme.OrderService#<init>(java.lang.String)",
                "java.field:com.acme.OrderService#save",
                "spring.bean:orderService",
                "jpa.entity:com.acme.Order",
                "db.table:catalog=@missing;schema=@missing;table=u:ORDERS",
                "db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS",
                "config.property:app.timeout.seconds",
                "test.junit.method:com.acme.OrderServiceTest#testAll",
                "liquibase.changeset:alice:1:db/changelog.xml",
                // Feature 509 (FR-010): the SQL script id row.
                "sql.script:db/V2__orders.sql",
                "struts.action:src/main/resources/struts-config.xml:9",
                "mybatis.statement:com.example.chain.DocumentDao.getDocuments",
                "mybatis.statement:com.example.chain.DocumentDao.markRead",
                "ftl.template:src/main/webapp/WEB-INF/ftl/workspace.ftl",
                "migration.risk:LEGACY_FRAMEWORK:619b4bd03a601b9b");
        assertThat(collisionBoundaryIds(doc)).containsExactly(
                "java.method:com.acme.OrderService#save()",
                "java.method:com.acme.OrderService#save(java.lang.String)",
                "java.method:com.acme.OrderService#save(com.acme.Order)",
                "java.constructor:com.acme.OrderService#<init>(java.lang.String)",
                "java.field:com.acme.OrderService#save");
    }

    private static void assertKindAndSource(
            ChainFixtureLoader.Loaded loaded,
            String artifactId,
            String kind,
            String sourceLocation
    ) {
        Artifact artifact = loaded.service().getArtifact(artifactId)
                .orElseThrow(() -> new AssertionError("missing chain artifact " + artifactId));
        assertThat(artifact.kind()).as(artifactId + " kind").isEqualTo(kind);
        assertThat(artifact.sourceLocation()).as(artifactId + " sourceLocation").isEqualTo(sourceLocation);
    }

    private static Path contractDocPath() {
        Path fromModule = Path.of("..", CONTRACT_DOC);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return Path.of(CONTRACT_DOC);
    }

    private static List<String> artifactExampleIds(String doc) {
        return section(doc, "## Artifact ID Rules", "## Collision Boundaries").stream()
                .filter(line -> line.startsWith("| `"))
                .map(line -> line.split("\\|", -1)[3].trim())
                .map(PluginArtifactIdContractTest::codeSpan)
                .toList();
    }

    private static List<String> collisionBoundaryIds(String doc) {
        return section(doc, "## Collision Boundaries", "## Edge Direction Rules").stream()
                .filter(line -> line.startsWith("- `"))
                .map(PluginArtifactIdContractTest::codeSpan)
                .toList();
    }

    private static List<String> section(String doc, String start, String end) {
        int startIndex = doc.indexOf(start);
        int endIndex = doc.indexOf(end);
        if (startIndex < 0 || endIndex < startIndex) {
            throw new AssertionError("missing contract doc section " + start + " before " + end);
        }
        return doc.substring(startIndex, endIndex).lines().toList();
    }

    private static String codeSpan(String value) {
        int first = value.indexOf('`');
        int last = value.lastIndexOf('`');
        if (first < 0 || last <= first) {
            throw new AssertionError("missing code span in " + value);
        }
        return value.substring(first + 1, last);
    }
}
