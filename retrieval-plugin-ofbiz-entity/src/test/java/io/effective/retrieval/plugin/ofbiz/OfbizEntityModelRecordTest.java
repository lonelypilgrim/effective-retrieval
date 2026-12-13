package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T100 — the plugin-internal OfbizEntityModel record: physicalTableName() derived behavior (override
 * vs derivation) and the field accessors that feed minting + evidence lines.
 */
class OfbizEntityModelRecordTest {

    @Test
    void physicalTableNameDerivesWhenNoOverride() {
        OfbizEntityModel m = new OfbizEntityModel("OrderHeader", null, "pkg", false, "f.xml", 7);
        assertThat(m.physicalTableName()).isEqualTo("ORDER_HEADER");
        assertThat(m.entityName()).isEqualTo("OrderHeader");
        assertThat(m.packageName()).isEqualTo("pkg");
        assertThat(m.isView()).isFalse();
        assertThat(m.sourcePath()).isEqualTo("f.xml");
        assertThat(m.line()).isEqualTo(7);
    }

    @Test
    void physicalTableNameHonorsExplicitOverride() {
        OfbizEntityModel m = new OfbizEntityModel("SalaryStep", "SALARY_STEP_NEW", null, false, "f.xml", 9);
        assertThat(m.physicalTableName()).isEqualTo("SALARY_STEP_NEW");
    }

    @Test
    void viewFlagDistinguishesViewEntities() {
        OfbizEntityModel view = new OfbizEntityModel("OrderHeaderAndItems", null, null, true, "f.xml", 3);
        assertThat(view.isView()).isTrue();
    }
}
