package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T100 edge cases (FR-002) — javaNameToDbName corner cases the base derivation test does not cover:
 * single char, already-uppercase first char, consecutive uppercase runs, trailing uppercase, digits.
 * These pin the exact OFBiz ModelUtil rule (upper first char; insert '_' before each subsequent
 * uppercase; upper-case all).
 */
class OfbizDerivationEdgeCaseTest {

    @Test
    void singleLowercaseCharUppercases() {
        assertThat(OfbizTableIdentity.javaNameToDbName("a")).isEqualTo("A");
    }

    @Test
    void alreadyUppercaseFirstCharStaysSingleSegment() {
        // First char is upper → no leading underscore; subsequent uppers split.
        assertThat(OfbizTableIdentity.javaNameToDbName("Product")).isEqualTo("PRODUCT");
    }

    @Test
    void consecutiveUppercaseRunsEachGetUnderscore() {
        // OFBiz ModelUtil inserts '_' before EVERY subsequent uppercase, including runs.
        assertThat(OfbizTableIdentity.javaNameToDbName("ABCRole")).isEqualTo("A_B_C_ROLE");
        assertThat(OfbizTableIdentity.javaNameToDbName("OFBizThing")).isEqualTo("O_F_BIZ_THING");
    }

    @Test
    void trailingUppercaseSplits() {
        assertThat(OfbizTableIdentity.javaNameToDbName("OrderH")).isEqualTo("ORDER_H");
    }

    @Test
    void digitsAreNotSplitButLowercaseStays() {
        assertThat(OfbizTableIdentity.javaNameToDbName("Address2")).isEqualTo("ADDRESS2");
        assertThat(OfbizTableIdentity.javaNameToDbName("Party3Role")).isEqualTo("PARTY3_ROLE");
    }

    @Test
    void emptyAndNullAreEmpty() {
        assertThat(OfbizTableIdentity.javaNameToDbName("")).isEmpty();
        assertThat(OfbizTableIdentity.javaNameToDbName(null)).isEmpty();
    }

    @Test
    void tableIdIsIdempotentUnderRederivation() {
        // Feeding an already-UPPER physical name to identity() is idempotent (unquoted re-uppercases).
        String once = OfbizTableIdentity.tableId(OfbizTableIdentity.javaNameToDbName("PartyRole"));
        assertThat(once).isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:PARTY_ROLE");
    }
}
