package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;

public final class ProjectProfileRootKinds {
    public static final ProjectProfileRootKind JAVA_SOURCE = ProjectProfileRootKind.of("java.source");
    public static final ProjectProfileRootKind JAVA_TEST = ProjectProfileRootKind.of("java.test");
    public static final ProjectProfileRootKind RESOURCE_MAIN = ProjectProfileRootKind.of("resource.main");
    public static final ProjectProfileRootKind RESOURCE_TEST = ProjectProfileRootKind.of("resource.test");
    public static final ProjectProfileRootKind WEB_RESOURCE = ProjectProfileRootKind.of("web.resource");
    public static final ProjectProfileRootKind SQL_SOURCE = ProjectProfileRootKind.of("sql.source");
    public static final ProjectProfileRootKind JSP_SOURCE = ProjectProfileRootKind.of("jsp.source");
    public static final ProjectProfileRootKind FTL_SOURCE = ProjectProfileRootKind.of("ftl.source");
    public static final ProjectProfileRootKind GENERATED_SOURCE = ProjectProfileRootKind.of("generated.source");

    private static final Map<ProjectProfileRootKind, List<String>> LEGACY_ALIASES = Map.of(
            JAVA_SOURCE, List.of("java"),
            JAVA_TEST, List.of("tests"),
            RESOURCE_MAIN, List.of("resources"),
            RESOURCE_TEST, List.of("testResources")
    );

    /** All shared root kinds known to the engine. */
    public static final List<ProjectProfileRootKind> ALL = List.of(
            JAVA_SOURCE, JAVA_TEST, RESOURCE_MAIN, RESOURCE_TEST, WEB_RESOURCE,
            SQL_SOURCE, JSP_SOURCE, FTL_SOURCE, GENERATED_SOURCE);

    private ProjectProfileRootKinds() {
    }

    /**
     * Feature 098: true when {@code key} is a recognized {@code sourceRoots} key — either a known
     * root-kind name ({@code java.source}, {@code resource.main}, …) or one of its legacy aliases
     * ({@code java}, {@code resources}, …). Profile loading uses this to diagnose and ignore an
     * unrecognized {@code sourceRoots} kind rather than silently misindex.
     */
    public static boolean isKnownConfiguredKey(String key) {
        return canonicalKind(key) != null;
    }

    /**
     * Feature 098: the canonical kind name for a configured key — maps a legacy alias
     * ({@code java} → {@code java.source}) or a canonical name to itself. Returns the key unchanged
     * when it is not a recognized kind, so callers that already validated the key get a stable name.
     */
    public static String canonicalName(String key) {
        ProjectProfileRootKind kind = canonicalKind(key);
        return kind == null ? key : kind.name();
    }

    private static ProjectProfileRootKind canonicalKind(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        for (ProjectProfileRootKind kind : ALL) {
            if (configuredKeys(kind).contains(key)) {
                return kind;
            }
        }
        return null;
    }

    public static List<String> configuredKeys(ProjectProfileRootKind kind) {
        List<String> aliases = LEGACY_ALIASES.getOrDefault(kind, List.of());
        if (aliases.isEmpty()) {
            return List.of(kind.name());
        }
        java.util.ArrayList<String> keys = new java.util.ArrayList<>(1 + aliases.size());
        keys.add(kind.name());
        keys.addAll(aliases);
        return List.copyOf(keys);
    }
}
