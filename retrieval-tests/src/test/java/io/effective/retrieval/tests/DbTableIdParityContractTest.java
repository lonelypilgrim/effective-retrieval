package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.plugin.entrypointxml.OfbizEntityTableNaming;
import io.effective.retrieval.plugin.ofbiz.OfbizTableIdentity;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 263 (T003, FR-002, SC-003) — the cross-plugin {@code db.table} id PARITY contract. This test lives
 * in {@code retrieval-tests}, the only module that can see BOTH plugins (Principle I: entrypoint-xml must NOT
 * import ofbiz-entity). It asserts that entrypoint-xml's replicated {@link OfbizEntityTableNaming#deriveTableName}
 * and feature 256's {@link OfbizTableIdentity#javaNameToDbName} produce the SAME structured {@code db.table}
 * id for a representative set of non-override entity names — so 263's minted {@code writes} target id is
 * byte-identical to 256's indexed {@code db.table} id and the two derivations cannot silently diverge.
 *
 * <p>It also DOCUMENTS the authorized-miss case: an entity declared with an explicit {@code <entity
 * table-name="...">} override (256 mints the table under the override name, NOT the derived name), so 263's
 * derived id differs from the indexed id → the non-dangling guard suppresses the link (no wrong link).
 */
class DbTableIdParityContractTest {

    /** A representative set of OFBiz-style PascalCase entity names (single word, multi-cap, acronym). */
    private static final List<String> ENTITY_NAMES = List.of(
            "Party", "OrderHeader", "OrderItemBilling", "Person", "GLAccount", "FinAccount",
            "Product", "InvoiceItem", "WorkEffort");

    @Test
    void derivedTableNameMatchesOfbizForEveryRepresentativeEntity() {
        for (String name : ENTITY_NAMES) {
            assertThat(OfbizEntityTableNaming.deriveTableName(name))
                    .as("derived table name for %s", name)
                    .isEqualTo(OfbizTableIdentity.javaNameToDbName(name));
        }
    }

    @Test
    void derivedDbTableIdEqualsOfbizIndexedIdForEveryRepresentativeEntity() {
        for (String name : ENTITY_NAMES) {
            // entrypoint-xml constructs the structured id via core-api ArtifactIds.databaseTable(derivedName).
            String xmlId = ArtifactIds.databaseTable(OfbizEntityTableNaming.deriveTableName(name));
            // ofbiz-entity mints the same structured id for a non-override entity.
            String ofbizId = ArtifactIds.databaseTable(OfbizTableIdentity.javaNameToDbName(name));
            assertThat(xmlId).as("structured db.table id for %s", name).isEqualTo(ofbizId);
        }
        // Spot-check the exact id string for the headline entity (256's encoded form: @missing + u: prefix).
        assertThat(ArtifactIds.databaseTable(OfbizEntityTableNaming.deriveTableName("OrderHeader")))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDER_HEADER");
    }

    @Test
    void explicitTableNameOverrideDivergesFromDerivationSoNoLinkWouldBeMinted() {
        // The documented authorized-miss (Edge Cases, SC-002): an entity "FooBar" whose entitymodel declares
        // an explicit <entity table-name="FB_LEGACY"> is indexed by 256 under FB_LEGACY, NOT the derived
        // FOO_BAR. 263 derives only from the entity NAME (it has no access to the override), so its derived id
        // differs from the indexed id → the non-dangling guard suppresses the writes link (no wrong link).
        String derived = OfbizEntityTableNaming.deriveTableName("FooBar"); // FOO_BAR
        String derivedId = ArtifactIds.databaseTable(derived);
        String overrideIndexedId = ArtifactIds.databaseTable("FB_LEGACY"); // what 256 would index under
        assertThat(derived).isEqualTo("FOO_BAR");
        assertThat(derivedId).isNotEqualTo(overrideIndexedId);
        // Concretely: the derived id would dangle against the override-indexed table.
        assertThat(derivedId).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:FOO_BAR");
        assertThat(overrideIndexedId).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:FB_LEGACY");
    }
}
