package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * T001 (FR-015, SC-005) — {@link DocTrust#derive} parameterized over the FULL {@code DocKind ×
 * DocStatus} product (10 × 8 = 80 cells), asserting the exact {@link DocTrust} per the normative table:
 * status-precedence (archived/superseded/deprecated) first, then the kind+status specifics, then the
 * conservative {@code INFORMATIONAL} floor (incl. the unknown-kind row + any non-listed cell).
 */
class DocTrustDeriveTest {

    static List<Arguments> allCells() {
        List<Arguments> cells = new ArrayList<>();
        for (DocKind kind : DocKind.values()) {
            for (DocStatus status : DocStatus.values()) {
                cells.add(Arguments.of(kind, status, expected(kind, status)));
            }
        }
        return cells;
    }

    // An INDEPENDENT re-statement of the normative table (NOT a call to derive) so the test pins the
    // contract rather than tautologically mirroring the implementation.
    private static DocTrust expected(DocKind kind, DocStatus status) {
        if (status == DocStatus.ARCHIVED) {
            return DocTrust.ARCHIVED;
        }
        if (status == DocStatus.SUPERSEDED) {
            return DocTrust.SUPERSEDED;
        }
        if (status == DocStatus.DEPRECATED) {
            return DocTrust.HISTORICAL;
        }
        if (kind == DocKind.JAVADOC && status == DocStatus.ACTIVE) {
            return DocTrust.AUTHORITATIVE;
        }
        if (kind == DocKind.GUIDE && status == DocStatus.ACTIVE) {
            return DocTrust.VERIFIED;
        }
        if (kind == DocKind.ADR && status == DocStatus.ACCEPTED) {
            return DocTrust.DECIDED;
        }
        if (kind == DocKind.PROPOSAL
                || (kind == DocKind.ADR && (status == DocStatus.DRAFT || status == DocStatus.PROPOSED))) {
            return DocTrust.PROPOSED;
        }
        if (kind == DocKind.RESEARCH || (kind == DocKind.SPEC && status == DocStatus.DRAFT)) {
            return DocTrust.RESEARCH;
        }
        return DocTrust.INFORMATIONAL; // readme/changelog + the conservative floor (incl. unknown kind).
    }

    @ParameterizedTest(name = "{0} + {1} -> {2}")
    @MethodSource("allCells")
    void deriveMapsEveryCellToTheNormativeTrust(DocKind kind, DocStatus status, DocTrust expected) {
        assertThat(DocTrust.derive(kind, status)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void unknownKindRowIsAlwaysInformationalUnlessStatusPrecedenceApplies() {
        assertThat(DocTrust.derive(DocKind.UNKNOWN, DocStatus.ACTIVE)).isEqualTo(DocTrust.INFORMATIONAL);
        assertThat(DocTrust.derive(DocKind.UNKNOWN, DocStatus.DRAFT)).isEqualTo(DocTrust.INFORMATIONAL);
        assertThat(DocTrust.derive(DocKind.UNKNOWN, DocStatus.ARCHIVED)).isEqualTo(DocTrust.ARCHIVED);
        assertThat(DocTrust.derive(DocKind.UNKNOWN, DocStatus.SUPERSEDED)).isEqualTo(DocTrust.SUPERSEDED);
        assertThat(DocTrust.derive(DocKind.UNKNOWN, DocStatus.DEPRECATED)).isEqualTo(DocTrust.HISTORICAL);
    }

    @org.junit.jupiter.api.Test
    void unrecognizedStatusStringIsTreatedAsActiveForDerivation() {
        // An unrecognized status string folds to ACTIVE (DocStatus.fromString) — so an unknown-status
        // guide derives VERIFIED (guide+active), not the floor.
        DocStatus folded = DocStatus.fromString("wip");
        assertThat(folded).isEqualTo(DocStatus.ACTIVE);
        assertThat(DocTrust.derive(DocKind.GUIDE, folded)).isEqualTo(DocTrust.VERIFIED);
    }

    @org.junit.jupiter.api.Test
    void specificRowsHoldByExactValue() {
        assertThat(DocTrust.derive(DocKind.GUIDE, DocStatus.ACTIVE)).isEqualTo(DocTrust.VERIFIED);
        assertThat(DocTrust.derive(DocKind.ADR, DocStatus.ACCEPTED)).isEqualTo(DocTrust.DECIDED);
        assertThat(DocTrust.derive(DocKind.PROPOSAL, DocStatus.ACTIVE)).isEqualTo(DocTrust.PROPOSED);
        assertThat(DocTrust.derive(DocKind.ADR, DocStatus.DRAFT)).isEqualTo(DocTrust.PROPOSED);
        assertThat(DocTrust.derive(DocKind.ADR, DocStatus.PROPOSED)).isEqualTo(DocTrust.PROPOSED);
        assertThat(DocTrust.derive(DocKind.RESEARCH, DocStatus.ACTIVE)).isEqualTo(DocTrust.RESEARCH);
        assertThat(DocTrust.derive(DocKind.SPEC, DocStatus.DRAFT)).isEqualTo(DocTrust.RESEARCH);
        assertThat(DocTrust.derive(DocKind.README, DocStatus.ACTIVE)).isEqualTo(DocTrust.INFORMATIONAL);
        assertThat(DocTrust.derive(DocKind.CHANGELOG, DocStatus.ACTIVE)).isEqualTo(DocTrust.INFORMATIONAL);
    }
}
