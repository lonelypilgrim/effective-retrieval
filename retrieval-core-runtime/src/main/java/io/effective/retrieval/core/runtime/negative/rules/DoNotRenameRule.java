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
import java.util.Optional;

/**
 * Feature 166 (FR-005/FR-005a) — DO_NOT_RENAME for a {@code java.method} bound BY NAME to a
 * {@code mybatis.statement}. Bounded join: method →({@code declares}, incoming)→ declaring {@code java.class}
 * →({@code class.implements_statement}, outgoing)→ {@code mybatis.statement}; the binding holds only when the
 * statement's {@code statementId == method.name}. When the {@code declares}/namespace join is unavailable the
 * rule emits NO constraint and a reduced-precision diagnostic — never fabricates (R3).
 *
 * <p>Multi-binding merge (FR-018): a method bound to several statements yields ONE constraint whose evidence
 * enumerates each bound statement.
 */
public final class DoNotRenameRule implements NegativeConstraintRule {

    static final String REASON =
            "This method name is bound by name to a MyBatis XML statement; renaming the Java method without "
                    + "renaming the XML statement id breaks the binding.";

    static final String DIAG_NO_JOIN = "negative.do_not_rename.reduced_precision";

    @Override
    public String code() {
        return NegativeConstraintCodes.DO_NOT_RENAME;
    }

    @Override
    public boolean appliesTo(Artifact subject) {
        return RuleSupport.KIND_JAVA_METHOD.equals(subject.kind());
    }

    @Override
    public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                        NegativeConstraintsConfig config, List<String> diagnostics) {
        String declaringTypeId = RuleSupport.declaringTypeId(snapshot, subject.id());
        if (declaringTypeId == null) {
            diagnostics.add(DIAG_NO_JOIN);
            return List.of();
        }
        String methodName = subject.name();
        if (methodName == null || methodName.isBlank()) {
            return List.of();
        }

        // The statement-binding links (class.implements_statement) are anchored on the DECLARING CLASS, not the
        // method; reach them via the declaring class's OUTGOING links.
        List<RawConstraint.Fact> facts = new ArrayList<>();
        for (Link link : snapshot.linksFrom(declaringTypeId)) {
            if (!RuleSupport.LINK_CLASS_IMPLEMENTS_STATEMENT.equals(link.type())) {
                continue;
            }
            String statementId = link.targetId();
            Optional<Artifact> statement = snapshot.artifact(statementId);
            if (statement.isEmpty()
                    || !RuleSupport.KIND_MYBATIS_STATEMENT.equals(statement.get().kind())) {
                continue;
            }
            String boundStatementId = RuleSupport.stringField(statement.get(), RuleSupport.FIELD_STATEMENT_ID);
            if (boundStatementId == null || !boundStatementId.equals(methodName)) {
                continue;
            }
            ConstraintEvidence evidence = RuleSupport.artifactEvidence(snapshot, statementId,
                    "statementId=" + boundStatementId);
            // The binding's certainty is the class.implements_statement LINK confidence (the load-bearing
            // by-name binding fact), not the statement artifact's — a MANUAL binding link → MANUAL fact (R10).
            facts.add(new RawConstraint.Fact(evidence, link.confidence()));
        }
        if (facts.isEmpty()) {
            return List.of();
        }
        return List.of(new RawConstraint(code(), Severity.DO_NOT, REASON, facts));
    }
}
