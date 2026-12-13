package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 514 (FR-001, FR-002): the one qualified-name predicate resolve_symbol's TYPE branch and check_facts'
 * nested-type path share. Equality or a suffix that starts on a segment boundary, case-insensitive, and never
 * true when either side is null or blank.
 */
class SymbolNameFormQualifiedNameMatchTest {

    @ParameterizedTest(name = "{0} vs {1} -> {2}")
    @CsvSource(nullValues = "NULL", value = {
            // equality, in any case
            "com.acme.ledger.InvoiceService, com.acme.ledger.InvoiceService, true",
            "com.acme.ledger.InvoiceService, COM.ACME.Ledger.invoiceservice, true",
            // a different package is not a match, whatever the simple name says
            "com.acme.ledger.InvoiceService, com.acme.billing.InvoiceService, false",
            // a suffix on a segment boundary: partly qualified and nested shorthand
            "com.acme.ledger.InvoiceService, ledger.InvoiceService, true",
            "com.acme.ledger.Invoice.Line, Invoice.Line, true",
            "com.acme.ledger.Invoice.Line, ledger.invoice.LINE, true",
            "com.acme.ledger.A.B.C, B.C, true",
            // a suffix inside a segment is refused
            "com.acme.subledger.InvoiceService, ledger.InvoiceService, false",
            "com.acme.ledger.XInvoice.Line, Invoice.Line, false",
            // leading or doubled dots are not a segment boundary (agy diff gate r1)
            "com.acme.ledger.InvoiceService, .InvoiceService, false",
            "com.acme.ledger.InvoiceService, ..InvoiceService, false",
            // the written name is longer than, or a prefix of, the stored one
            "ledger.InvoiceService, com.acme.ledger.InvoiceService, false",
            "com.acme.ledger.InvoiceService, com.acme.ledger, false",
            // null and blank on either side
            "NULL, com.acme.ledger.InvoiceService, false",
            "'', com.acme.ledger.InvoiceService, false",
            "'   ', com.acme.ledger.InvoiceService, false",
            "com.acme.ledger.InvoiceService, NULL, false",
            "com.acme.ledger.InvoiceService, '', false",
            "com.acme.ledger.InvoiceService, '  ', false",
    })
    void matchesOnEqualityOrASegmentSuffixOnly(String stored, String written, boolean expected) {
        assertThat(SymbolNameForm.qualifiedNameMatches(stored, written)).isEqualTo(expected);
    }

    /**
     * Plan D1: no trimming. check_facts passed its token through unchanged before 514, and resolve_symbol trims
     * the name before classifying, so a stray space is a different spelling on both callers.
     */
    @ParameterizedTest
    @CsvSource({"' com.acme.ledger.InvoiceService'", "'com.acme.ledger.InvoiceService '"})
    void surroundingWhitespaceIsNotTrimmed(String written) {
        assertThat(SymbolNameForm.qualifiedNameMatches("com.acme.ledger.InvoiceService", written)).isFalse();
    }
}
