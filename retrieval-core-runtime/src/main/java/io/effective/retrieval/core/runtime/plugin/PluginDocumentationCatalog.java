package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.workflow.PluginPlaybook;
import java.util.List;

public class PluginDocumentationCatalog {
    public List<Diagnostic> validate(PluginDocumentation documentation) {
        boolean hasOverview = documentation.sections().stream().anyMatch(section -> "overview".equals(section.id()));
        if (hasOverview) {
            return List.of();
        }
        return List.of(new Diagnostic("plugin.docs_missing_required", DiagnosticSeverity.ERROR,
                "Plugin documentation requires overview section", List.of(), null, List.of(),
                "Add overview docs", "catalog", "core"));
    }

    public String sanitize(String markdown) {
        return markdown == null ? "" : markdown.replaceAll("(?is)<script.*?</script>", "");
    }

    public List<String> playbookSummaries(List<PluginPlaybook> playbooks, int maxResponseSize) {
        int max = Math.max(1, maxResponseSize);
        return (playbooks == null ? List.<PluginPlaybook>of() : playbooks).stream()
                .map(playbook -> playbook.id() + ": " + playbook.title() + " (" + playbook.workflowIntentId() + ")")
                .filter(summary -> summary.length() <= max)
                .toList();
    }

    public String playbookSection(PluginPlaybook playbook, boolean detailed) {
        String summary = playbook.id() + ": " + playbook.title() + " (" + playbook.workflowIntentId() + ")";
        if (!detailed) {
            return summary;
        }
        return summary
                + "\nEvidence: " + playbook.evidenceSemantics()
                + "\nDiagnostics: " + playbook.diagnostics()
                + "\nBounds: " + playbook.bounds();
    }
}
