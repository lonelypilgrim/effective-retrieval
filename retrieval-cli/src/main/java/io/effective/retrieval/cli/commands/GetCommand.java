package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;

public record GetCommand(String artifactId, boolean includeIncoming, boolean includeOutgoing, int neighborLimit) {
    public String render(RetrievalEnvelope<Artifact> envelope) {
        StringBuilder output = new StringBuilder();
        output.append("Artifact: ");
        output.append(envelope.result() == null ? "<missing>" : envelope.result().id()).append('\n');
        output.append("Confidence: highest=").append(envelope.responseConfidence().highest())
                .append(", lowest=").append(envelope.responseConfidence().lowest())
                .append(", counts=").append(envelope.responseConfidence().countsByBand()).append('\n');
        return output.toString();
    }
}
