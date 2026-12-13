package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 288 (T006, INV-1, AC-005) — the 247 IdentityContract analog. For the SAME config-SQL
 * value/property, the {@code db.table} id minted by {@link SqlConfigTableArtifactFactory} MUST equal
 * the {@code reads}/{@code writes} link target id emitted by {@link SqlConfigTableLinkExtractor}
 * byte-identically (the guard against a dangling-drop regression — {@code InMemoryGraphSnapshot}
 * silently drops a link whose target is not a minted artifact). AND the minted node's evidence source
 * path/line range must equal the emitted link's evidence source for that SAME property (evidence-path
 * parity), so ids could not pass while evidence silently drifted.
 */
class SqlConfigTableIdentityContractTest {

    @Test
    void unqualifiedReadNodeIdEqualsLinkTargetIdAndEvidenceParityHolds() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.resources",
                "SELECT id FROM CMS_RESOURCES", "src/main/resources/opencms.properties", 12, 12);

        Artifact table = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property)).getFirst();
        Link link = new SqlConfigTableLinkExtractor().extract(context(List.of(property))).getFirst();

        assertThat(table.id()).isEqualTo(link.targetId());
        assertThat(table.evidence().getFirst().sourcePath())
                .isEqualTo(link.evidence().getFirst().sourcePath());
        assertThat(table.evidence().getFirst().lineStart())
                .isEqualTo(link.evidence().getFirst().lineStart());
        assertThat(table.evidence().getFirst().lineEnd())
                .isEqualTo(link.evidence().getFirst().lineEnd());
    }

    @Test
    void schemaQualifiedWriteNodeIdEqualsLinkTargetId() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.audit.write",
                "UPDATE ARCHIVE.ORDERS SET STATUS = 'CLOSED'", "src/main/resources/opencms.properties", 3, 3);

        Artifact table = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property)).getFirst();
        Link link = new SqlConfigTableLinkExtractor().extract(context(List.of(property))).getFirst();

        assertThat(table.id()).isEqualTo(link.targetId());
        assertThat(link.type()).isEqualTo("writes");
    }

    @Test
    void quotedIdentifierNodeIdEqualsLinkTargetId() {
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.order",
                "SELECT * FROM \"Order\"", "src/main/resources/opencms.properties", 1, 1);

        Artifact table = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property)).getFirst();
        Link link = new SqlConfigTableLinkExtractor().extract(context(List.of(property))).getFirst();

        assertThat(table.id()).isEqualTo(link.targetId());
        assertThat(table.id()).isEqualTo("db.table:catalog=@missing;schema=@missing;table=q:Order");
    }

    @Test
    void commaJoinMultiRefPropertyMintsTwoNodesEachMatchingItsOwnLinkTargetId() {
        // A single property whose value comma-joins TWO tables must mint TWO db.table nodes, and each
        // MUST match its own link's target id — not just "some" id in the set (INV-1 holds per-ref, not
        // merely in aggregate).
        Artifact property = SqlConfigTableArtifactFactoryTest.property("db.query.orders_and_customers",
                "SELECT * FROM ORDERS, CUSTOMERS", "src/main/resources/opencms.properties", 5, 5);

        List<Artifact> tables = SqlConfigTableArtifactFactory.tablesFromProperties(List.of(property));
        List<Link> links = new SqlConfigTableLinkExtractor().extract(context(List.of(property)));

        assertThat(tables).hasSize(2);
        assertThat(links).hasSize(2);
        List<String> tableIds = tables.stream().map(Artifact::id).sorted().toList();
        List<String> linkTargetIds = links.stream().map(Link::targetId).sorted().toList();
        assertThat(tableIds).isEqualTo(linkTargetIds);
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
