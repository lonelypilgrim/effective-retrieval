package io.effective.retrieval.core.runtime.negative.rules;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintRule;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.RawConstraint;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 166 (FR-008) — DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION for a {@code db.table} that is the target of ≥1
 * {@code changeset.creates_table} link. Bounded: {@code linksTo(tableId)} filtered to
 * {@code changeset.creates_table}; evidence enumerates each defining changeset (FR-018). A table with NO
 * defining changeset (first-producer/code-only, the 091b/144 limitation) yields NO constraint — never a false
 * EXACT.
 */
public final class DoNotEditTableRule implements NegativeConstraintRule {

    static final String REASON =
            "This table is defined by a Liquibase changeset; schema edits must go through a NEW changeset, "
                    + "not a hand edit of the table or an existing changeset.";

    @Override
    public String code() {
        return NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION;
    }

    @Override
    public boolean appliesTo(Artifact subject) {
        return RuleSupport.KIND_DB_TABLE.equals(subject.kind());
    }

    @Override
    public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                        NegativeConstraintsConfig config, List<String> diagnostics) {
        List<RawConstraint.Fact> facts = new ArrayList<>();
        for (Link link : snapshot.linksTo(subject.id())) {
            if (!RuleSupport.LINK_CHANGESET_CREATES_TABLE.equals(link.type())) {
                continue;
            }
            String changesetId = link.sourceId();
            ConstraintEvidence evidence = RuleSupport.artifactEvidence(snapshot, changesetId, null);
            facts.add(new RawConstraint.Fact(evidence, link.confidence()));
        }
        if (facts.isEmpty()) {
            return List.of();
        }
        return List.of(new RawConstraint(code(), Severity.DO_NOT, REASON, facts));
    }
}
