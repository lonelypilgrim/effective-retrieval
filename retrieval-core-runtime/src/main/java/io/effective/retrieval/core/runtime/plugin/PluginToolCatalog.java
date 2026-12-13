package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public class PluginToolCatalog {
    private static final Pattern TOOL_NAME = Pattern.compile("[a-z][a-z0-9-]*\\.[a-z][a-z0-9_]*");

    public List<Diagnostic> validate(List<PluginToolDescriptor> tools) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (PluginToolDescriptor tool : tools) {
            if (!names.add(tool.name())) {
                diagnostics.add(diagnostic("plugin.tool_duplicate", tool.name()));
            }
            if (!TOOL_NAME.matcher(tool.name()).matches()) {
                diagnostics.add(diagnostic("plugin.tool_invalid", tool.name()));
            }
            if (tool.maxResponseSize() <= 0) {
                diagnostics.add(diagnostic("plugin.tool_unbounded", tool.name()));
            }
        }
        return diagnostics;
    }

    private Diagnostic diagnostic(String code, String toolName) {
        return new Diagnostic(code, DiagnosticSeverity.ERROR, code + " " + toolName,
                List.of(), null, List.of(), "Fix plugin tool descriptor", "catalog", "core");
    }
}
