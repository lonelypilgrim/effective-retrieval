package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.api.model.structure.CompletenessState;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import java.util.List;

/**
 * Feature 395 (ROADMAP #297) — the packet a caller gets when the prompt is above
 * {@link PacketPromptBounds#CEILING}.
 *
 * <p>It is an ordinary {@link RelatedContextResponse}: no new type, no new top-level key, every one of
 * the fifteen declared components present. What makes it a refusal is what it says, not what it is.
 *
 * <p><b>Named and package-visible rather than inlined in the service</b>, for the reason feature 335
 * extracted {@code seedSearchControls} and feature 336 extracted {@code applySeedSuppression}: a body
 * that exists only inside a caller cannot be asserted, and this is exactly the site where a dropped
 * argument goes unnoticed. It is also a pure function — no index, no snapshot, no temp directory — so
 * the wire contract can be pinned without a service. (The tests still drive it THROUGH the service:
 * a correct factory beside a service that still echoes would pass a factory-level test, and the
 * MCP/CLI parity test could not see it either, because two identical echoes are equal.)
 */
public final class PromptCeilingRefusal {

    /**
     * The {@code prompt} component of a refusal. A fixed constant — never the caller's text, never
     * {@code null}, never {@code ""}.
     *
     * <p>{@code null} and {@code ""} are both wrong for the same reason and it is not style:
     * {@code RelatedContextResponse} is a record, and {@code ResponseJson}'s Rule 1 descends into
     * {@code Map} and {@code List} only. Before feature 498 a record's null component serialized as
     * {@code "prompt":null}; since 498 the record's class-level {@code NON_EMPTY} omits it instead.
     * Either way the reply contradicts the tool's own {@code $defs.directPacket}, where
     * {@code prompt} is {@code {"type":"string"}} and is listed in {@code required}. Feature 386
     * settled the shape on the sibling surface: where an echo cannot be complete it becomes a
     * placeholder, never a fragment. A prefix would also make the refusal's size depend on the prompt,
     * which is the one thing this packet must not do.
     */
    public static final String PROMPT_PLACEHOLDER = "<prompt omitted: over the declared limit>";

    /**
     * The refusal's diagnostic code. In this surface's own {@code related.*} namespace, beside
     * {@code related.unknown_seed}, {@code related.seed_kind_narrowed} and
     * {@code related.seed_suppressed}. Deliberately NOT a member of {@code SearchDiagnosticCodes}: it
     * is not a search diagnostic and is never a {@code RefinementHint.reason}, so it needs no roster
     * edit and passes no roster validation — the same reasoning feature 394 applied to
     * {@code retrieval.refinement_hints_shed}.
     */
    public static final String CODE = "related.prompt_ceiling_exceeded";

    /** The {@code completeness} bound's name — the caller-visible input this bound cut. */
    public static final String BOUND_NAME = "prompt";

    /**
     * The {@code intentEvidence} entry when the caller supplied no {@code intent}.
     *
     * <p>NOT {@code "default:understand"}, which is what the assembler emits for a prompt it read and
     * found no modify token in. This prompt was not read. Two different facts must not share one
     * token, and this surface already distinguishes {@code caller-override:} from a matched-token list
     * for exactly that reason.
     */
    public static final String EVIDENCE_NOT_READ = "prompt-not-read:over-ceiling";

    private PromptCeilingRefusal() {
    }

    /**
     * @param actualCodePoints the prompt's length in Unicode code points — counted, and the only work
     *                         performed on the prompt
     * @param callerIntent     the caller's explicit {@code intent}, or null when they supplied none.
     *                         Echoing an input is not a claim about the prompt
     * @param generationId     from the service's own fields, never from a snapshot load
     * @param snapshotId       likewise
     * @param freshness        likewise
     */
    public static RelatedContextResponse packet(int actualCodePoints, RelatedIntent callerIntent,
            String generationId, String snapshotId, String freshness) {
        RelatedIntent intent = callerIntent == null ? RelatedIntent.UNDERSTAND : callerIntent;
        String confidence = callerIntent == null ? "low" : "high";
        List<String> evidence = callerIntent == null
                ? List.of(EVIDENCE_NOT_READ)
                : List.of("caller-override:" + intent.wire());

        // The count appears in EXACTLY TWO places on the wire: the completeness bound's integer, and
        // this sentence. The summary below names the LIMIT, which is a constant, and never the count —
        // so the refusal's serialized size varies only with the count's decimal digits, twice over.
        // A third mention makes SC-002's exact 4-byte prediction false, which is the point of stating
        // it as an equality rather than as a bound.
        String message = "The prompt is " + actualCodePoints + " code points; this tool accepts at "
                + "most " + PacketPromptBounds.CEILING + ". Nothing was searched and nothing was "
                + "truncated. Send the failing symbol, file or a one-line description instead of the "
                + "whole report.";

        // retained = 0 / dropped = the whole prompt: the unit is prompt code points, NONE of which
        // were used and ALL of which were not. Both integers are machine-readable, which Constitution
        // VI requires — an agent must not have to parse the sentence above to learn either number.
        // relaxable = false: no caller control raises this bound, and feature 339's own javadoc is
        // explicit that telling an agent retrying cannot help beats handing it a knob that does not.
        // posture is null (the key is omitted): nothing was traversed, so no negative claim is
        // licensed — 339 FR-015.
        CompletenessView completeness = new CompletenessView(
                CompletenessState.BUDGET_PARTIAL,
                List.of(new CompletenessView.BoundRef(BOUND_NAME, PacketPromptBounds.CEILING, false,
                        0, actualCodePoints, null)),
                null);

        return new RelatedContextResponse(
                PROMPT_PLACEHOLDER,
                intent.wire(),
                confidence,
                evidence,
                generationId,
                snapshotId,
                freshness,
                Summary.ofDeterministic("No context was assembled: the prompt exceeds this tool's "
                        + "declared limit of " + PacketPromptBounds.CEILING + " code points."),
                CompletenessPayload.of(completeness),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                // OmittedAccount counts what the PACKER dropped from an assembled packet under a byte
                // budget. Nothing was assembled, so nothing was dropped; reporting the refusal there
                // would make one field mean two different things on one surface.
                OmittedAccount.none(),
                List.of(DiagnosticNote.warn(CODE, message)));
    }
}
