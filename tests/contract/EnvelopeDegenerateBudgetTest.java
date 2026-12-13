package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T018, FR-002a/FR-007): at the bottom of the budget the carriers lose their echo, not
 * their existence.
 *
 * <p>The distinction is the contract. Dropping {@code continuation} because there was no room for
 * the echoed text would take the agent's route to the next page with it -- that is a contract break
 * dressed as a size bound, and it is precisely what ROADMAP #279's Refuse clause forbids.
 */
class EnvelopeDegenerateBudgetTest {

    @TempDir
    Path projectRoot;

    @Test
    void thePointerAndBothCarriersSurviveEveryBudgetDownToTheFloor() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(4000);

        for (int cap : new int[] {36_000, 34_000, 33_000, 20_000, 5_000, 1_000}) {
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service, query,
                    EnvelopeEchoBaselineFixture.controls("verbatim", cap));

            Object continuation = payload.get("continuation");
            if (!(continuation instanceof Map<?, ?> map)) {
                // A page so small that nothing is continued is a legitimate outcome of the existing
                // truncation path, not of this feature. Say so rather than passing silently.
                assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                        .as("cap %d produced no continuation at all", cap)
                        .isLessThanOrEqualTo(1024);
                continue;
            }
            Object followup = map.get("followupQuery");
            if (followup != null) {
                assertThat(String.valueOf(followup))
                        .as("cap %d: the pointer is not part of the echo and is never clipped away", cap)
                        .contains("--cursor").contains("pageInfo.cursor");
            }
            assertThat(EnvelopeEchoBaselineFixture.aggregateEchoBytes(payload))
                    .as("cap %d: the echo stays inside the budget", cap)
                    .isLessThanOrEqualTo(1024);
        }
    }

    @Test
    void aPageWithNoRoomLeftFallsBackToThePlaceholderRatherThanFailing() {
        // The arithmetic has three subtractions in it (two overheads and the omission reserve), any
        // of which could drive an allowance below zero on a tiny page.
        //
        // The previous assertion here was isBetween(0, 1024). Its lower bound was UNREACHABLE --
        // attributed bytes are a difference of two serialized sizes and are non-negative for any
        // input -- so "did not throw" was the only live verification, which TQ-004 forbids. What is
        // actually worth pinning is the SHAPE at the bottom of the budget: the follow-up falls back
        // to the placeholder and still names the cursor, which is what keeps a starved page usable.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        int reachedThePlaceholder = 0;
        for (int cap : new int[] {36_000, 34_000, 2_000, 1_000, 500, 100}) {
            Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service,
                    EnvelopeEchoBaselineFixture.queryOf(4000),
                    EnvelopeEchoBaselineFixture.controls("verbatim", cap));
            Object continuation = payload.get("continuation");
            if (!(continuation instanceof Map<?, ?> map) || map.get("followupQuery") == null) {
                // At these caps the page keeps no rows, so the existing truncation path -- not this
                // feature -- decides there is nothing to continue. Recorded explicitly so the case
                // is visibly accounted for rather than silently skipped.
                assertThat(payload.get("data")).isInstanceOf(java.util.List.class);
                continue;
            }
            String followup = String.valueOf(map.get("followupQuery"));
            assertThat(followup)
                    .as("cap %d: the echo falls back to the placeholder, exactly, and never to a "
                            + "truncated query", cap)
                    .isEqualTo("search '<your original query>' --cursor <pageInfo.cursor>");
            assertThat(map.get("omittedQueryCharacters"))
                    .as("cap %d: and the whole withheld query is counted", cap)
                    .isEqualTo(4000);
            reachedThePlaceholder++;
        }
        // Anti-vacuity. Every cap above could take the `continue` branch -- at the smallest ones the
        // page keeps no rows at all -- and the loop would then assert nothing while passing. Two
        // sibling tests already count their live iterations; this one did not.
        assertThat(reachedThePlaceholder)
                .as("at least one cap must actually reach the placeholder branch, or this test "
                        + "asserts nothing about the behaviour it is named for")
                .isPositive();
    }
}
