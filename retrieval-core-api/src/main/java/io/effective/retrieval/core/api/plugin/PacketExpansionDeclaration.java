package io.effective.retrieval.core.api.plugin;

/**
 * Feature 501: a plugin's statement that context-packet expansion follows one of its own link types, under one
 * intent, in one direction, at one weight.
 *
 * <p>It is a positive, per-type act, never derived from a tier (feature 371 forbids an ungated tier fallback),
 * and it extends the frozen baseline rather than editing it: a declaration for a type the baseline already follows
 * is ignored with {@code linktype.packet.baseline_collision}. Packet expansion follows a declared link from the
 * seeds only (hop 1), never from a candidate the walk discovered.
 *
 * @param linkType  a link type the declaring plugin owns ({@code PluginDescriptor.linkTypes()})
 * @param intent    the packet intent that follows it
 * @param direction {@link Direction#INCOMING} follows the link from its target to its source (the seed's
 *                  dependents); {@link Direction#OUTGOING} from its source to its target
 * @param weightBp  the per-edge weight in basis points, 1..10000, on the scale of the baseline tables
 */
public record PacketExpansionDeclaration(String linkType, Intent intent, Direction direction, int weightBp) {

    public enum Intent { UNDERSTAND, MODIFY }

    public enum Direction { OUTGOING, INCOMING }

    public PacketExpansionDeclaration {
        if (linkType == null || linkType.isBlank()) {
            throw new IllegalArgumentException("packet expansion linkType must be non-blank");
        }
        if (intent == null) {
            throw new IllegalArgumentException("packet expansion intent must be set");
        }
        if (direction == null) {
            throw new IllegalArgumentException("packet expansion direction must be set");
        }
        if (weightBp < 1 || weightBp > 10_000) {
            throw new IllegalArgumentException("packet expansion weightBp must be 1..10000; observed: " + weightBp);
        }
    }
}
