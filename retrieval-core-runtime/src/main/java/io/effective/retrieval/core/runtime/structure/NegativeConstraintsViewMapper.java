package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 166 — maps the core-runtime {@code NegativeConstraintsBlock} into the core-api
 * {@link NegativeConstraintsView} embedded in {@code ArtifactStructure} (core-api MUST NOT depend on
 * core-runtime). A faithful 1:1 projection — no logic, no re-ordering.
 */
final class NegativeConstraintsViewMapper {

    private NegativeConstraintsViewMapper() {
    }

    static NegativeConstraintsView toView(NegativeConstraintsBlock block) {
        if (block == null) {
            return null;
        }
        List<NegativeConstraintsView.Constraint> constraints = new ArrayList<>();
        for (NegativeConstraint constraint : block.constraints()) {
            List<NegativeConstraintsView.Evidence> evidence = new ArrayList<>();
            for (ConstraintEvidence row : constraint.evidence()) {
                evidence.add(new NegativeConstraintsView.Evidence(
                        row.type(), row.id(), row.file(), row.line(), row.detail()));
            }
            constraints.add(new NegativeConstraintsView.Constraint(
                    constraint.code(), constraint.severity().name(), constraint.reason(),
                    constraint.confidence().name(), evidence,
                    constraint.evidenceTruncated(), constraint.evidenceOmittedCount()));
        }
        return new NegativeConstraintsView(block.clean(), constraints, block.truncated(),
                block.omittedCount(), block.followupHandle(), block.configWarnings());
    }
}
