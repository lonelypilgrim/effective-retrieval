package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (final review I-B) — a structural guard on {@code McpRetrievalFacade}'s response
 * REBUILDS.
 *
 * <p><b>The defect this exists for.</b> The served tokenization mode is stamped once, on the shared
 * service path, which is what FR-016/RC-003 mean by "both surfaces from the shared construction
 * path". But the MCP facade does not always pass the response through: on two branches it
 * reconstructs it — {@code withBindingVerdict} (the `retrieval.not_indexed` rewrite) and
 * {@code withIndexingDiagnostic} (an async index in progress). Both used the back-compat
 * constructors, which default {@code tokenizationMode} to null. So on the same project in the same
 * state, {@code er search} printed {@code Tokenization: legacy} while {@code search_artifacts}
 * returned {@code "tokenizationMode": null} — the exact one-surface-only asymmetry FR-016 was written
 * to prevent, on the CLI-vs-MCP axis it names.
 *
 * <p><b>Why the guard is structural rather than behavioural.</b> Both methods are private and fire
 * only in states that need a bound service plus an in-flight indexing job. A behavioural test would
 * be an integration harness for a one-line carry-through, and — more importantly — it would pin the
 * two sites that exist today while doing nothing about the third one somebody adds next year. The
 * failure mode here is "a new rebuild forgets the field", and that is a property of the FILE, so the
 * file is what this reads.
 *
 * <p>The synthesized {@code indexingInProgressResponse()} is exempt by construction: it does not
 * rebuild from an existing response, and it describes a state with no served index at all, where a
 * null mode is the honest value rather than a dropped one.
 *
 * <p>Feature 516 (plan D5) routed both rewrites through one rebuild, {@code rebuiltWith}, which passes the
 * mode (and 507's {@code queryGrounding}) as constructor arguments. So the guard now requires every rebuild to
 * carry both, by argument or by {@code withTokenizationMode}, and requires each former site to call the one
 * rebuild, so that a rewrite reintroduced beside it is still found.
 */
class TokenizationModeSurvivesResponseRebuildsTest {

    private static final Path FACADE = Path.of(
            "src/main/java/io/effective/retrieval/mcp/McpRetrievalFacade.java");

    @Test
    void everyResponseRebuildCarriesTheServedTokenizationMode() throws IOException {
        String source = Files.readString(FACADE);
        List<String> offenders = new ArrayList<>();
        int rebuilds = 0;

        int at = 0;
        while ((at = source.indexOf("new AgentNavigationResponse<>(", at)) >= 0) {
            int end = source.indexOf(";", at);
            String statement = source.substring(at, end < 0 ? source.length() : end);
            at += "new AgentNavigationResponse<>(".length();

            // Only REBUILDS -- a construction that copies from an existing `response`. A synthesized
            // response (literal arguments, no served index) has no mode to carry.
            if (!statement.contains("response.generationId()")) {
                continue;
            }
            rebuilds++;
            boolean mode = statement.contains(".withTokenizationMode(") || statement.contains("response.tokenizationMode()");
            if (!mode || !statement.contains("response.queryGrounding()")) {
                offenders.add(statement.lines().findFirst().orElse(statement));
            }
        }

        assertThat(rebuilds)
                .as("the guard must actually find the rebuilds it is guarding, or it passes vacuously "
                        + "the moment the construction is refactored or renamed")
                .isGreaterThanOrEqualTo(1);
        // Feature 516: both rewrites (withBindingVerdict, withIndexingDiagnostic) go through the one rebuild.
        assertThat(source.split("return rebuiltWith\\(response, ", -1).length - 1)
                .as("both former rebuild sites call rebuiltWith").isEqualTo(2);
        assertThat(offenders)
                .as("every McpRetrievalFacade rebuild must carry response.tokenizationMode() and (516) "
                        + "response.queryGrounding() through; "
                        + "the back-compat constructors silently default it to null, which is how MCP "
                        + "came to return null while the CLI printed the real value (FR-016/RC-003)")
                .isEmpty();
    }
}
