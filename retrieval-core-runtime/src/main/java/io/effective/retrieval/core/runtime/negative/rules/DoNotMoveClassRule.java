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
 * Feature 166 (FR-006/C1) — DO_NOT_MOVE_CLASS for a {@code java.class} referenced by qualified name from an
 * XML-sourced {@code spring.bean}. SINGLE bounded read: {@code linksTo(classId)} filtered to
 * {@code configured_as}; for each, the source {@code spring.bean} is emitted ONLY when its field
 * {@code xmlSource == "spring-xml"}. An annotation bean ({@code annotationType}/{@code beanSourceKind}, no
 * {@code xmlSource}) emits NOTHING (moving an annotated class is safe). There is NO {@code injects} path and NO
 * {@code className}-equality scan (both DELETED — would require a full-graph scan, FR-004/SC-009 violation).
 */
public final class DoNotMoveClassRule implements NegativeConstraintRule {

    static final String REASON =
            "This class is wired by qualified name from a Spring XML bean definition; moving or renaming the "
                    + "class changes the FQN the XML references and breaks the wiring.";

    @Override
    public String code() {
        return NegativeConstraintCodes.DO_NOT_MOVE_CLASS;
    }

    @Override
    public boolean appliesTo(Artifact subject) {
        return RuleSupport.KIND_JAVA_CLASS.equals(subject.kind());
    }

    @Override
    public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                        NegativeConstraintsConfig config, List<String> diagnostics) {
        List<RawConstraint.Fact> facts = new ArrayList<>();
        for (Link link : snapshot.linksTo(subject.id())) {
            if (!RuleSupport.LINK_CONFIGURED_AS.equals(link.type())) {
                continue;
            }
            String beanId = link.sourceId();
            Optional<Artifact> bean = snapshot.artifact(beanId);
            if (bean.isEmpty() || !RuleSupport.KIND_SPRING_BEAN.equals(bean.get().kind())) {
                continue;
            }
            String xmlSource = RuleSupport.stringField(bean.get(), RuleSupport.FIELD_XML_SOURCE);
            if (!RuleSupport.XML_SOURCE_SPRING_XML.equals(xmlSource)) {
                continue; // annotation bean (no xmlSource) — moving an annotated class is safe.
            }
            ConstraintEvidence evidence = RuleSupport.artifactEvidence(snapshot, beanId, null);
            facts.add(new RawConstraint.Fact(evidence, link.confidence()));
        }
        if (facts.isEmpty()) {
            return List.of();
        }
        return List.of(new RawConstraint(code(), Severity.DO_NOT, REASON, facts));
    }
}
