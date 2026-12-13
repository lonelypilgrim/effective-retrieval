package io.effective.retrieval.plugin.entrypointxml;

import java.util.List;
import java.util.Map;

/**
 * Feature 261 (D-1a-i) — one profile-declared XML selector rule (data-model.md). A rule matches XML config
 * elements by LOCAL NAME (namespace-insensitive), filters by attribute matching ({@code where}, scalar or
 * list-valued — Feature 262), composes a file-scoped id from {@code idAttributes}, optionally maps
 * {@code urlAttribute} to {@code urlPatterns}, and resolves a handler via the {@link HandlerDescriptor} (at
 * most one level of child navigation) OR joins to a service entrypoint via the {@link JoinDescriptor}
 * (Feature 262).
 *
 * <p>Feature 262 (D-1a-ii): a rule declares its {@code kind} (one of the three fixed plugin kinds; default
 * {@code entrypoint.profile} so every 261 rule is byte-identical). The minted artifact's kind is the rule's
 * {@code kind}; the {@code name} field is only a human label in the reason/diagnostics. A rule carries EITHER
 * a {@code handler} (direct-Java / service shape) OR a {@code join} (service-route shape) — never both
 * (validated at config-parse time; a rule with both is skipped with {@code entrypoint-xml.malformed_settings}).
 *
 * @param name         optional human label (reason/diagnostics only); may be blank
 * @param kind         the minted artifact kind (one of the three fixed kinds; default entrypoint.profile)
 * @param files        ant-style globs (≥1) selecting the config files this rule applies to
 * @param element      the matched element local name
 * @param where        attribute filters on the matched element (AND; scalar-equality or list-membership)
 * @param idAttributes ordered attribute names composing the file-scoped id (≥1)
 * @param urlAttribute optional attribute name populating {@code urlPatterns} (may be null)
 * @param handler      the handler descriptor (direct/service shape; null for a join rule)
 * @param join         the join descriptor (service-route shape; null for a handler rule)
 * @param engineAttribute       optional attribute holding the service engine value (service shape; may be null)
 * @param declaredTargetAttributes ordered attribute names whose first present value is the declared target
 *                                 (service shape; may be empty)
 * @param persistenceTerminal   Feature 263: optional persistence-terminal descriptor (service shape; null when
 *                              absent → no {@code writes} links → byte-identical 262)
 */
public record EntrypointXmlRule(String name, String kind, List<String> files, String element,
                                Map<String, List<String>> where, List<String> idAttributes,
                                String urlAttribute, HandlerDescriptor handler, JoinDescriptor join,
                                String engineAttribute, List<String> declaredTargetAttributes,
                                PersistenceTerminal persistenceTerminal) {

    /** Feature 262: the default kind when a rule omits {@code kind} — keeps 261 rules byte-identical. */
    public static final String DEFAULT_KIND = "entrypoint.profile";

    public EntrypointXmlRule {
        kind = kind == null || kind.isBlank() ? DEFAULT_KIND : kind.trim();
        files = List.copyOf(files == null ? List.of() : files);
        where = copyWhere(where);
        idAttributes = List.copyOf(idAttributes == null ? List.of() : idAttributes);
        declaredTargetAttributes = List.copyOf(declaredTargetAttributes == null ? List.of()
                : declaredTargetAttributes);
    }

    private static Map<String, List<String>> copyWhere(Map<String, List<String>> where) {
        if (where == null || where.isEmpty()) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, List<String>> copy = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : where.entrySet()) {
            copy.put(e.getKey(), List.copyOf(e.getValue()));
        }
        return java.util.Collections.unmodifiableMap(copy);
    }

    /**
     * Feature 261/262 convenience constructor (legacy 7-arg shape, used by tests + 261 callers): a direct
     * {@code entrypoint.profile} handler rule with a SCALAR {@code where}. The {@code where} map is widened to
     * the list-valued form (each scalar becomes a singleton list). No join, no engine/target attributes.
     */
    public EntrypointXmlRule(String name, List<String> files, String element, Map<String, String> where,
                             List<String> idAttributes, String urlAttribute, HandlerDescriptor handler) {
        this(name, DEFAULT_KIND, files, element, widen(where), idAttributes, urlAttribute, handler, null,
                null, List.of(), null);
    }

    /** Widen a legacy scalar {@code where} map to the list-valued form (each value → singleton list). */
    static Map<String, List<String>> widen(Map<String, String> scalar) {
        if (scalar == null || scalar.isEmpty()) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, List<String>> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> e : scalar.entrySet()) {
            out.put(e.getKey(), List.of(e.getValue()));
        }
        return out;
    }

    /** True iff this rule carries a join descriptor (the service-route shape). */
    public boolean isJoinRule() {
        return join != null;
    }

    /**
     * The handler descriptor: at most one level of child navigation ({@code childElement}), an optional
     * {@code where} attr filter on the (child) handler element, and the attribute names holding the handler
     * FQCN/location ({@code classAttribute}) and method name ({@code methodAttribute}).
     *
     * @param childElement  optional ONE-level child local name; null → read handler attrs from the matched
     *                      element itself
     * @param where         attr filters on the handler element (AND; scalar-equality or list-membership)
     * @param classAttribute attribute holding the handler FQCN/location (required)
     * @param methodAttribute attribute holding the handler method name; null when the rule names none
     *                        (Feature 510: a route may name only its handler class or bean)
     */
    public record HandlerDescriptor(String childElement, Map<String, List<String>> where,
                                    String classAttribute, String methodAttribute) {
        public HandlerDescriptor {
            where = copyWhere(where);
        }

        /** Legacy scalar-{@code where} convenience factory (261 + tests): each scalar → singleton list. */
        public static HandlerDescriptor scalar(String childElement, Map<String, String> where,
                                               String classAttribute, String methodAttribute) {
            return new HandlerDescriptor(childElement, widen(where), classAttribute, methodAttribute);
        }
    }

    /**
     * Feature 262 — the join descriptor (service-route shape): navigate ONE level to {@code childElement}
     * (the routing {@code event}), filter by {@code where} (e.g. {@code type ∈ {service, service-multi}}),
     * read the joined service name from {@code nameAttribute} ({@code invoke}), and join to the service
     * entrypoint of kind {@code targetKind}.
     *
     * @param childElement   the ONE-level child local name carrying the routing event (e.g. {@code event})
     * @param where          attr filters selecting the routing child (scalar-equality or list-membership)
     * @param nameAttribute  the attribute holding the joined service name (e.g. {@code invoke})
     * @param targetKind     the service-entrypoint kind to join to (e.g. {@code entrypoint.profile.service})
     */
    public record JoinDescriptor(String childElement, Map<String, List<String>> where, String nameAttribute,
                                 String targetKind) {
        public JoinDescriptor {
            where = copyWhere(where);
        }
    }

    /**
     * Feature 263 (D-1a-iii, FR-003) — the optional persistence-terminal descriptor on a service rule: the
     * service {@code engine} value that triggers a persistence terminal and the (reused 256) {@code linkType}
     * to mint. The entity name is the already-captured {@code declaredTarget} ({@code default-entity-name});
     * there is intentionally NO {@code verbAttribute} (entity-auto is 100% writes — verb capture dropped).
     * When this descriptor is absent (null on the rule), the plugin mints NO {@code writes} links and the
     * trace surface is byte-identical to 262.
     *
     * @param engine   the service-engine value whose {@code declaredTarget} resolves to a {@code db.table}
     *                 (e.g. {@code entity-auto})
     * @param linkType the (reused 256) link type to mint service→{@code db.table} (e.g. {@code writes})
     */
    public record PersistenceTerminal(String engine, String linkType) {
        public PersistenceTerminal {
            engine = engine == null ? null : engine.trim();
            linkType = linkType == null ? null : linkType.trim();
        }
    }
}
