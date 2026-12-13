package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T012 / FR-002/FR-010/FR-011/FR-012) — deterministic rule-based intent interpretation +
 * strict caller-override parsing.
 */
class IntentInterpretationTest {

    @Test
    void understandIsTheDefault() {
        assertThat(RelatedIntent.interpret("how does patient save work")).isEqualTo(RelatedIntent.UNDERSTAND);
        assertThat(RelatedIntent.matchedTokens("how does patient save work")).isEmpty();
    }

    @Test
    void modifyTokensResolveToModify() {
        for (String token : new String[] {"change", "modify", "refactor", "rename", "safe", "edit"}) {
            assertThat(RelatedIntent.interpret("please " + token + " this method"))
                    .as("token %s → modify", token).isEqualTo(RelatedIntent.MODIFY);
        }
    }

    @Test
    void callerOverrideParsesStrictly() {
        assertThat(RelatedIntent.parseStrict("understand")).isEqualTo(RelatedIntent.UNDERSTAND);
        assertThat(RelatedIntent.parseStrict("MODIFY")).isEqualTo(RelatedIntent.MODIFY);
        assertThat(RelatedIntent.parseStrict(null)).isNull();
        assertThat(RelatedIntent.parseStrict("  ")).isNull();
    }

    @Test
    void deferredIntentsAreRejected() {
        for (String bad : new String[] {"debug", "test", "security", "migration", "architecture", "unknown"}) {
            assertThatThrownBy(() -> RelatedIntent.parseStrict(bad))
                    .as("deferred intent %s rejected", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
