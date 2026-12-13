package io.effective.retrieval.core.api.model;

/**
 * Feature 395 (ROADMAP #297): the input boundary of the CONTEXT-PACKET path.
 *
 * <p>{@code assemble_related_context} (MCP) and {@code er related-context} (CLI) take free text and
 * hand it to the index. Before this feature that path had no ceiling, no verbose-query guard, and it
 * echoed the caller's prompt back into the packet verbatim — so a 208,007-code-point paste produced a
 * 215,254-byte packet that was 96.6% the paste and retrieved nothing.
 *
 * <p><strong>Why this is not a second field on {@link QueryGuardBounds}.</strong> That class is the
 * fixed bounds of the verbose-query guard, and this is not the guard: it bounds a different path, it
 * was decided by a different instrument, and either may be re-decided without the other. Adjacency in
 * one class is how a later feature moves both while intending to move one — the drift ROADMAP
 * {@code #270} exists to catch, in the other direction. The two constants happen to carry the same
 * value today; that coincidence is a measurement, not a definition, and nothing may read one for the
 * other.
 */
public final class PacketPromptBounds {

    private PacketPromptBounds() {
    }

    /**
     * Refuse a context-packet prompt STRICTLY LONGER than this many Unicode code points. A prompt of
     * exactly {@code CEILING} is served. Never truncated, never reduced, never scanned: the only work
     * performed on such a prompt is counting its length.
     *
     * <p><strong>The value is the verdict of a rule registered before the instrument existed</strong>
     * ({@code specs/395-packet-prompt-ceiling/measurement/decision.md}): the smallest candidate of
     * {2,000, 5,000, 8,192, 10,000, 25,000, 50,000} whose packet-recall@10 loss on the pinned slice has
     * a point estimate below 0.01, a version-clustered 95% CI excluding a loss of 0.02, and a CI lower
     * bound of exactly 0 at four decimals. Measured on run {@code slice-v1-009-packet}, n = 1,000: at
     * 25,000 the loss is 0.0010, CI [0.0000, 0.0034]; five instances are refused and one of them was
     * scoring.
     *
     * <p><strong>The instrument is the PACKET's, not the ranked page's</strong> — gold-file recall over
     * {@code rankedResources} resolved through {@code evidencePacket[].sourcePath}. The two surfaces
     * return different objects and their numbers are never compared.
     *
     * <p><strong>It overturned the registered prediction, and that is the interesting result.</strong>
     * The prediction was 8,192 — the value {@code assemble_related_context.schema.json} has advertised
     * since feature 180 and that nothing has ever enforced (feature 312: no JSON-Schema validator on the
     * MCP dispatch path). At 8,192 the CI lower bound is 0.0011, so the loss IS distinguishable from
     * zero: five scored instances between 8,192 and 25,000 retrieve gold, two of them perfectly. The
     * declared limit was not merely unenforced — it was wrong, and the schema moved to this value rather
     * than this value moving to the schema.
     *
     * <p><strong>Checked at {@code RetrievalService.assembleRelatedContext} and nowhere else.</strong>
     * That is the one method {@code McpRetrievalFacade} and {@code RetrievalCliFacade} both reach. The
     * row proposed {@code RetrievalService.seedSearch}; that site is bypassed whenever the caller
     * supplies {@code seedArtifactIds} (measured: a 208,007-code-point prompt with one seed id still
     * produced a 212,233-byte packet with the port never called), it cannot express a refusal, and
     * {@code assemble_fix_context} — the other tool the row named — takes no prompt at all.
     */
    public static final int CEILING = 25_000;
}
