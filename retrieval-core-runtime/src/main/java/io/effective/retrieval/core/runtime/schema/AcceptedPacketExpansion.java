package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import java.util.Objects;

/**
 * Feature 501: a packet-expansion declaration the registry accepted (owned, and not lost to a conflict), with the
 * plugin it came from. The census names that plugin, and the policy's baseline-collision diagnostic cites it.
 */
public record AcceptedPacketExpansion(PacketExpansionDeclaration declaration, String pluginId) {
    public AcceptedPacketExpansion {
        Objects.requireNonNull(declaration, "declaration");
        Objects.requireNonNull(pluginId, "pluginId");
    }
}
