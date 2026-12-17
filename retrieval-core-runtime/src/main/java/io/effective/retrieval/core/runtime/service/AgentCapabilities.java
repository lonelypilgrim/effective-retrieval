package io.effective.retrieval.core.runtime.service;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Root-level prerequisites only. Each handler still verifies its own inputs and authority. */
public record AgentCapabilities(boolean ordinary, boolean strict) {
    private static final String BEHAVIOR = "search_code_by_behavior";
    private static final List<String> FULL = List.of("er_lookup","find_callers","find_usages","open_source",
            "cite_source","er_project","navigate_java","find_change_tests","trace_service_candidates");

    static boolean readable(Path root) {
        return SourceAccess.available(root);
    }

    public static AgentCapabilities probe(Path root) {
        if (!readable(root)) return new AgentCapabilities(false,false);
        try (var guard = new LinuxSourceGuard(); var project = guard.root(root)) {
            project.stamp();
            return new AgentCapabilities(true,true);
        } catch (IOException | RuntimeException | LinkageError unsupported) {
            return new AgentCapabilities(true,false);
        }
    }

    public List<String> defaults(boolean behavior) {
        if (!ordinary) return List.of("er_project");
        if (!strict || !behavior) return FULL;
        var all = new ArrayList<>(FULL);
        all.add(BEHAVIOR);
        return List.copyOf(all);
    }

    private String status(String name) {
        if ("er_project".equals(name)) return "eligible";
        if (FULL.contains(name)) return ordinary ? "eligible" : "unsupported";
        if (!strict) return "unsupported";
        return BEHAVIOR.equals(name) ? "conditional" : "eligible";
    }

    Map<String,Object> report(List<String> tools, boolean behavior) {
        return report(tools,behavior,false);
    }

    Map<String,Object> report(List<String> tools, boolean behavior, boolean suppressed) {
        var operations = new LinkedHashMap<String,String>();
        for (String name : tools)
            if (FULL.contains(name) || BEHAVIOR.equals(name)) operations.put(name,status(name));
        boolean graph = !Collections.disjoint(tools,List.of("find_callers","navigate_java","find_change_tests","trace_service_candidates"));
        boolean lookup = tools.contains("er_lookup");
        boolean open = tools.contains("open_source");
        boolean references = lookup && (open || tools.contains("cite_source"));
        String reason = !ordinary ? "filesystem_unavailable" : strict ? "ready" : "strict_unavailable";
        String next = !ordinary ? "restart_with_supported_root" : strict ? "use_enabled_tools"
                : lookup ? "use_er_lookup" : "check_environment";
        return Map.of("operations",operations,"verification",strict ? "strict" : ordinary ? "file" : "unavailable",
                "graphVerification",!graph ? "excluded" : strict ? "strict" : ordinary ? "sites" : "unavailable",
                "reason",reason,"next",next,
                "references",references ? status("open_source") : "excluded",
                "semantic",!lookup || !open ? "excluded" : suppressed ? "unsupported" : behavior ? status(BEHAVIOR) : "unconfigured");
    }
}
