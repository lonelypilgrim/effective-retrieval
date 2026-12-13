package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.RetrievalError;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;

/**
 * Feature 053 D7: renders {@link RetrievalEnvelope} of a single
 * {@link Artifact} to markdown or plain text.
 */
public final class GetArtifactRenderer {

    private final ResponseFormat format;

    public GetArtifactRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(RetrievalEnvelope<Artifact> envelope) {
        if (envelope == null) return "";
        StringBuilder out = new StringBuilder();
        Artifact artifact = envelope.result();
        out.append("# get_artifact");
        if (envelope.generation() != null) {
            out.append(" — freshness=").append(envelope.generation().freshness());
        }
        out.append("\n\n");
        if (artifact == null) {
            RetrievalError error = envelope.error();
            out.append(emoji("🔴", "[NONE]")).append(" Artifact not found.");
            if (error != null && error.hint() != null && !error.hint().isBlank()) {
                out.append(" ").append(error.hint());
            }
            out.append("\n\n");
        } else {
            out.append("## ").append(artifact.id()).append('\n');
            out.append("- kind: ").append(artifact.kind()).append('\n');
            if (artifact.module() != null && !artifact.module().isBlank()) {
                out.append("- module: ").append(artifact.module()).append('\n');
            }
            if (artifact.name() != null && !artifact.name().isBlank()) {
                out.append("- name: ").append(artifact.name()).append('\n');
            }
            if (artifact.qualifiedName() != null && !artifact.qualifiedName().isBlank()) {
                out.append("- qualifiedName: ").append(artifact.qualifiedName()).append('\n');
            }
            if (artifact.summary() != null && !artifact.summary().isBlank()) {
                out.append("- summary: ").append(artifact.summary()).append('\n');
            }
            if (artifact.sourceLocation() != null && !artifact.sourceLocation().isBlank()) {
                out.append("- source: ").append(artifact.sourceLocation()).append('\n');
            }
            if (!artifact.evidence().isEmpty()) {
                out.append("- evidence: ").append(artifact.evidence().size()).append(" entry/ies\n");
            }
            out.append('\n');
        }
        if (!envelope.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (Diagnostic d : envelope.diagnostics()) {
                out.append("- ").append(d.code()).append(": ").append(d.message()).append('\n');
            }
            out.append('\n');
        }
        if (envelope.truncated()) {
            out.append(followUpHint()).append(" Response truncated; re-issue with larger maxResponseSize.\n");
        }
        return out.toString();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String followUpHint() {
        return format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
    }
}
