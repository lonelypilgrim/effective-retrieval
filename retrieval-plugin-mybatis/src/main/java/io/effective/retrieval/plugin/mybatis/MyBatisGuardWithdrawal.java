package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 458 (FR-008): attributes a lost role to guard pruning alone. The statement's text and place are
 * unchanged, and re-deriving it from this run's inputs with pruning off reproduces the prior link exactly, so
 * pruning is the only difference between the prior fact and its absence now.
 */
final class MyBatisGuardWithdrawal {
    private MyBatisGuardWithdrawal() {
    }

    /**
     * Whether the statement could have lost a link to pruning at all; cheap, so the counterfactual runs only after.
     * The replacement must be COMPLETE: an exhausted budget can drop a reachable role that pruning did not rule out.
     */
    static boolean unchanged(Artifact old, Artifact replacement) {
        return replacement != null && old.fields().get("sql") instanceof String sql
                && sql.equals(replacement.fields().get("sql")) && old.sourceLocation().equals(replacement.sourceLocation())
                && replacement.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> analysis
                && "COMPLETE".equals(analysis.get("coverage"));
    }

    static boolean proves(Artifact old, Artifact replacement, Link link, List<Link> legacy) {
        return unchanged(old, replacement) && legacy.stream().anyMatch(candidate -> candidate.id().equals(link.id())
                && candidate.type().equals(link.type()) && candidate.targetId().equals(link.targetId())
                && Objects.equals(candidate.fields().get(MyBatisAnalysis.FIELD), link.fields().get(MyBatisAnalysis.FIELD)));
    }
}
