package io.effective.retrieval.tests.eval.agenttask;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;

/**
 * Feature 170 — the pinned, reviewed expected signal for a benchmark row (spec Key Entities
 * "Ground-Truth Expectation"; FR-002/FR-016). A small SEALED hierarchy (one variant per row) — each
 * variant carries only the pins its scorer needs and is constructed DERIVED-OR-THROW: a null /
 * shape-mismatched / non-distinct-negative-control combination throws {@link IllegalArgumentException}
 * at construction so fixture-id drift surfaces loudly (Edge Case "Malformed/null expectation"), never
 * as a trivial pass.
 *
 * <p>Every pinned id/label MUST be anchored to the fixture's INDEPENDENTLY-KNOWN ground truth (FR-016)
 * — the anchoring lives in the harness next to each pin; this type only enforces non-blankness and the
 * distinct-negative-control invariant.
 */
public sealed interface GroundTruthExpectation
        permits GroundTruthExpectation.CompletenessExpectation,
                GroundTruthExpectation.TokenBudgetExpectation,
                GroundTruthExpectation.Tier1PrecisionExpectation,
                GroundTruthExpectation.CoverageGapExpectation,
                GroundTruthExpectation.TableReadersExpectation,
                GroundTruthExpectation.DoNotRenameExpectation {

    static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must be non-blank");
        }
        return value;
    }

    static void distinct(String positive, String negativeControl, String label) {
        if (positive.equals(negativeControl)) {
            throw new IllegalArgumentException(
                    label + " negative-control id must be DISTINCT from the positive subject: " + positive);
        }
    }

    /**
     * Row {@code packet.completeness} (US1/FR-006): the genuine Tier-1 call-evidence test id, the
     * expected caller-tier-membership section name, and the FIXED facet denominator (3 for the
     * plain-Java scorecard subject; {@code tables} is recorded N/A, never counted).
     */
    record CompletenessExpectation(
            String tier1TestId,
            String callerTierSection,
            int facetDenominator
    ) implements GroundTruthExpectation {
        public CompletenessExpectation {
            tier1TestId = required(tier1TestId, "tier1TestId");
            callerTierSection = required(callerTierSection, "callerTierSection");
            if (facetDenominator <= 0) {
                throw new IllegalArgumentException("facetDenominator must be > 0; was " + facetDenominator);
            }
        }
    }

    /**
     * Row {@code packet.tokenBudget} (US2/FR-007): the subject id + the test TOKEN budget. The byte
     * ceiling is NOT pinned as a literal — the scorer DERIVES it from the served packet
     * ({@code min(effectiveTokenBudget*4, 262144)}), so the assertion stays faithful to the packer for
     * any budget.
     */
    record TokenBudgetExpectation(
            String subjectId,
            int tokenBudget
    ) implements GroundTruthExpectation {
        public TokenBudgetExpectation {
            subjectId = required(subjectId, "subjectId");
            if (tokenBudget <= 0) {
                throw new IllegalArgumentException("tokenBudget must be > 0; was " + tokenBudget);
            }
        }
    }

    /**
     * Row {@code tests.tier1Precision} (US3/FR-008): the subject id, the expected Tier-1 (call-evidence)
     * test id, the expected P@k (1.0 for this fixture), and the naming-only negative-control id
     * ({@code WidgetServiceTest}) that MUST be absent from the call-evidence set.
     */
    record Tier1PrecisionExpectation(
            String subjectId,
            String tier1TestId,
            String namingOnlyNegativeControlId,
            double expectedPak
    ) implements GroundTruthExpectation {
        public Tier1PrecisionExpectation {
            subjectId = required(subjectId, "subjectId");
            tier1TestId = required(tier1TestId, "tier1TestId");
            namingOnlyNegativeControlId = required(namingOnlyNegativeControlId, "namingOnlyNegativeControlId");
            distinct(tier1TestId, namingOnlyNegativeControlId, "tier1Precision");
            if (!(expectedPak >= 0.0) || !(expectedPak <= 1.0)) {
                throw new IllegalArgumentException("expectedPak must be in [0.0, 1.0]; was " + expectedPak);
            }
        }
    }

    /**
     * Row {@code tests.coverageGap} (US4/FR-009): the uncovered subject id (expecting a
     * {@code no-test-link} gap) and the covered-control subject id (expecting no gap).
     */
    record CoverageGapExpectation(
            String uncoveredSubjectId,
            String coveredControlSubjectId
    ) implements GroundTruthExpectation {
        public CoverageGapExpectation {
            uncoveredSubjectId = required(uncoveredSubjectId, "uncoveredSubjectId");
            coveredControlSubjectId = required(coveredControlSubjectId, "coveredControlSubjectId");
            distinct(uncoveredSubjectId, coveredControlSubjectId, "coverageGap");
        }
    }

    /**
     * Row {@code trace.tableToReaders} (US5/FR-010): the table name, the expected reader/writer
     * statement ids + access, and the unbound-table negative-control name. Recall is computed against
     * the known {reader, writer} set (== 2) by the scorer.
     */
    record TableReadersExpectation(
            String tableName,
            String readerStatementId,
            Access readerAccess,
            String writerStatementId,
            Access writerAccess,
            String unboundTableControl
    ) implements GroundTruthExpectation {
        public TableReadersExpectation {
            tableName = required(tableName, "tableName");
            readerStatementId = required(readerStatementId, "readerStatementId");
            writerStatementId = required(writerStatementId, "writerStatementId");
            unboundTableControl = required(unboundTableControl, "unboundTableControl");
            if (readerAccess == null || writerAccess == null) {
                throw new IllegalArgumentException("reader/writer access must be non-null");
            }
            distinct(tableName, unboundTableControl, "tableReaders");
            distinct(readerStatementId, writerStatementId, "tableReaders(reader/writer)");
        }
    }

    /**
     * Row {@code constraint.doNotRename} (US6/FR-015): the bound method id (expecting a
     * {@code DO_NOT_RENAME} EXACT constraint citing the bound statement), and the unbound-method control
     * id (expecting NO constraint).
     */
    record DoNotRenameExpectation(
            String boundMethodId,
            Severity expectedSeverity,
            Confidence expectedConfidence,
            String expectedEvidenceDetail,
            String unboundMethodControlId
    ) implements GroundTruthExpectation {
        public DoNotRenameExpectation {
            boundMethodId = required(boundMethodId, "boundMethodId");
            expectedEvidenceDetail = required(expectedEvidenceDetail, "expectedEvidenceDetail");
            unboundMethodControlId = required(unboundMethodControlId, "unboundMethodControlId");
            if (expectedSeverity == null || expectedConfidence == null) {
                throw new IllegalArgumentException("expectedSeverity/expectedConfidence must be non-null");
            }
            distinct(boundMethodId, unboundMethodControlId, "doNotRename");
        }
    }
}
