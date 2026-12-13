package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 263 (T002a, FR-002) — the REPLICATED OFBiz {@code javaNameToDbName} derivation living in
 * entrypoint-xml (Principle I: this plugin MUST NOT import the ofbiz-entity plugin). The cross-plugin parity
 * contract ({@code DbTableIdParityContractTest} in retrieval-tests, which sees both plugins) guards that this
 * stays byte-identical to {@code OfbizTableIdentity.javaNameToDbName}; THIS unit pins the convention itself:
 * uppercase the first char, insert {@code _} before each subsequent uppercase char, all upper-cased.
 */
class OfbizEntityTableNamingTest {

    @Test
    void singleWordEntityUppercasesWithNoUnderscore() {
        // Party -> PARTY (the headline single-word case).
        assertThat(OfbizEntityTableNaming.deriveTableName("Party")).isEqualTo("PARTY");
    }

    @Test
    void camelCaseEntityInsertsUnderscoreBeforeEachInteriorUppercase() {
        // OrderHeader -> ORDER_HEADER; OrderItemBilling -> ORDER_ITEM_BILLING (multi-segment).
        assertThat(OfbizEntityTableNaming.deriveTableName("OrderHeader")).isEqualTo("ORDER_HEADER");
        assertThat(OfbizEntityTableNaming.deriveTableName("OrderItemBilling"))
                .isEqualTo("ORDER_ITEM_BILLING");
    }

    @Test
    void consecutiveUppercaseAcronymGetsAnUnderscoreBeforeEachInteriorCap() {
        // The OFBiz ModelUtil convention inserts '_' before EVERY interior uppercase char (no acronym
        // special-casing): GLAccount -> G_L_ACCOUNT (each of L, A is an interior cap).
        assertThat(OfbizEntityTableNaming.deriveTableName("GLAccount")).isEqualTo("G_L_ACCOUNT");
        // FinAccount -> FIN_ACCOUNT (single interior cap at 'A').
        assertThat(OfbizEntityTableNaming.deriveTableName("FinAccount")).isEqualTo("FIN_ACCOUNT");
    }

    @Test
    void firstCharIsUppercasedUnconditionallyEvenWhenAlreadyLower() {
        // A leading lower-case char is uppercased without an underscore (the first char is never prefixed).
        assertThat(OfbizEntityTableNaming.deriveTableName("party")).isEqualTo("PARTY");
        assertThat(OfbizEntityTableNaming.deriveTableName("fooBar")).isEqualTo("FOO_BAR");
    }

    @Test
    void nullOrEmptyEntityNameYieldsEmptyString() {
        assertThat(OfbizEntityTableNaming.deriveTableName(null)).isEmpty();
        assertThat(OfbizEntityTableNaming.deriveTableName("")).isEmpty();
    }
}
