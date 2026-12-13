package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 296: {@link RankedResult#withRole} and field-preserving copiers. */
class RankedResultRoleTest {

    @Test
    void withRoleSetsRoleAndCopiersPreserveIt() {
        SourceLocation location = new SourceLocation("config/app.properties", 10, 10,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        ContentMatchEvidence contentMatch = new ContentMatchEvidence(ContentMatchRole.DEFINES, "PATIENT");
        RankedResult original = new RankedResult("config.property:db.driver", "config.property:db.driver",
                "db.driver", "db.driver", MatchPhase.BM25, 2, 0.9, List.of("searchableText"),
                "config/app.properties", true, "match", Confidence.INFERRED, List.of("driver"),
                "config.property", "core", ModuleSource.DECLARED, location, contentMatch, null);

        RankedResult withRole = original.withRole(ConfigPropertyRoles.MESSAGE_BUNDLE);

        assertThat(withRole.role()).isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(withRole.withConfidence(Confidence.HEURISTIC).role())
                .isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(withRole.withRank(5).role()).isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(withRole.withContentMatch(contentMatch).role())
                .isEqualTo(ConfigPropertyRoles.MESSAGE_BUNDLE);
        assertThat(original.role()).isNull();
    }

    @Test
    void backCompatConstructorsDefaultRoleNull() {
        RankedResult compact = new RankedResult("id", "id", MatchPhase.EXACT, 1, 1.0, List.of(), "x");
        assertThat(compact.role()).isNull();

        RankedResult thirteen = new RankedResult("id", "id", "n", "q", MatchPhase.BM25, 1, 0.5,
                List.of("f"), "src", true, "e", Confidence.HEURISTIC, List.of());
        assertThat(thirteen.role()).isNull();
    }
}
