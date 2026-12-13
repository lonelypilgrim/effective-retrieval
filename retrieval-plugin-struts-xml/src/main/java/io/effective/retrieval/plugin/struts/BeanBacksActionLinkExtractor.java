package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Feature 060 (C3 fix) — emits {@code bean.backs_action} links from
 * {@code struts.action} artifacts to their backing {@code spring.bean}.
 *
 * <p>Replaces the pre-060 {@code StrutsBeanLinkExtractor}, which read
 * {@code bean.fields().get("class")} while the spring-beans plugin actually
 * persists the class FQN under {@code "className"} — silently emitting zero
 * links on every real corpus.
 *
 * <p>Three-tier resolution (feature 062 adds tier 0; Session 2026-05-29 Q1 =
 * Option A; data-model R3):
 * <ol>
 *   <li><b>EXACT (class→bean-id, feature 062)</b> — the action's {@code type}
 *       (the Struts2 {@code class} attribute) equals a Spring bean id. On
 *       Struts2 + Spring (Spring {@code ObjectFactory}) {@code class="…"} names a
 *       bean id, not a class FQN. Emit one EXACT link. Bean ids contain no
 *       {@code '.'} and FQNs do, so this tier and the class-FQN tier do not both
 *       match the same value under the standard convention; this is a best-effort
 *       invariant (a bean id containing {@code '.'} is not code-enforced) and, in
 *       that pathological case, tier 0 wins deterministically.</li>
 *   <li><b>EXACT (class→className FQN)</b> — case-sensitive match between the
 *       action's {@code type} attribute and any spring.bean's {@code className}
 *       field. On exactly one match, emit one EXACT link. On 2+ matches, emit
 *       {@code bean.backs_action_ambiguous} (WARN) and pick the lexicographically
 *       smallest bean id.</li>
 *   <li><b>INFERRED</b> fallback — when tiers 0 and 1 return ZERO, look up the
 *       action's {@code name} attribute against bean ids. On exactly one
 *       match, emit one INFERRED link. On 2+ matches, emit
 *       {@code bean.backs_action_ambiguous} and pick the lexicographically
 *       smallest id.</li>
 * </ol>
 *
 * <p>Diagnostic ordering guard (Round 1 F16): {@code bean.backs_action_unresolved}
 * (INFO, {@code DiagnosticBudget}-sampled by callers) fires ONLY after ALL THREE
 * tiers return zero matches — never prematurely between tiers.
 */
final class BeanBacksActionLinkExtractor {

    static final String PRODUCER = "struts-xml";
    static final String LINK_TYPE = "bean.backs_action";
    static final String DIAGNOSTIC_AMBIGUOUS = "bean.backs_action_ambiguous";
    static final String DIAGNOSTIC_UNRESOLVED = "bean.backs_action_unresolved";

    private static final String GENERATION_ID = "graph-1";

    List<Link> extract(List<Artifact> actions, List<Artifact> beans, Consumer<Diagnostic> sink) {
        return extract(actions, beans, StrutsSettings.DEFAULT, sink);
    }

    List<Link> extract(List<Artifact> actions, List<Artifact> beans, StrutsSettings settings,
                       Consumer<Diagnostic> sink) {
        Map<String, List<Artifact>> beansByClassName = new HashMap<>();
        Map<String, Artifact> beansById = new TreeMap<>();
        // Feature 070: bean name → beans, for the action-path tier. A multimap
        // (mirroring beansByClassName) so the 2+-match ambiguity rule is real at
        // this seam even though upstream 061 id-dedup usually collapses duplicate
        // names to one before link extraction.
        Map<String, List<Artifact>> beansByName = new HashMap<>();
        for (Artifact bean : beans) {
            Object className = bean.fields().get("className");
            if (className != null) {
                beansByClassName.computeIfAbsent(className.toString(), k -> new ArrayList<>()).add(bean);
            }
            // Bean id is the artifact name for spring.bean per SpringXmlBeanArtifactExtractor.
            beansById.put(bean.name(), bean);
            beansByName.computeIfAbsent(bean.name(), k -> new ArrayList<>()).add(bean);
        }

        List<Link> links = new ArrayList<>();
        for (Artifact action : actions) {
            Object typeAttr = action.fields().get("type");
            Object nameAttr = action.fields().get("name");
            String typeStr = typeAttr == null ? null : typeAttr.toString();
            String nameStr = nameAttr == null ? null : nameAttr.toString();

            // Tier 0 (Feature 062): EXACT class-attribute → bean-id match. On
            // Struts2 + Spring (Spring ObjectFactory), <action class="…"> names a
            // Spring bean id, not a class FQN. Bean ids contain no '.' while FQNs do,
            // so this id index and the className index (tier 1) never both match the
            // same class value — resolution stays deterministic and unambiguous.
            Artifact byClassId = typeStr == null ? null : beansById.get(typeStr);
            if (byClassId != null) {
                links.add(buildLink(action, byClassId, typeStr, Confidence.EXACT,
                        "Struts action backed by Spring bean — bean-id match"));
                continue;
            }

            // Tier 1: EXACT class-FQN match.
            List<Artifact> exactMatches = typeStr == null ? List.of()
                    : beansByClassName.getOrDefault(typeStr, List.of());
            if (exactMatches.size() == 1) {
                links.add(buildLink(action, exactMatches.get(0), typeStr, Confidence.EXACT,
                        "Struts action backed by Spring bean — class FQN match"));
                continue;
            }
            if (exactMatches.size() >= 2) {
                List<Artifact> sorted = new ArrayList<>(exactMatches);
                sorted.sort((a, b) -> a.id().compareTo(b.id()));
                Artifact picked = sorted.get(0);
                List<String> rejected = sorted.stream().skip(1).map(Artifact::id).toList();
                sink.accept(ambiguousDiagnostic(action, typeStr, picked.id(), rejected));
                links.add(buildLink(action, picked, typeStr, Confidence.EXACT,
                        "Struts action backed by Spring bean — class FQN match"));
                continue;
            }

            // Tier 2: INFERRED bean-id-matches-action-name fallback.
            Artifact byName = nameStr == null ? null : beansById.get(nameStr);
            if (byName != null) {
                links.add(buildLink(action, byName, typeStr, Confidence.INFERRED,
                        "Struts action backed by Spring bean — name/id fallback"));
                continue;
            }

            // Tier 3 (Feature 070, OPT-IN): action-path == bean-name convention
            // (Struts 1 + Spring DelegatingActionProxy). Runs ONLY after tiers 0–2
            // miss, so it never supersedes an EXACT/INFERRED resolution. Gated on
            // the project opting in AND the action path matching a configured pattern.
            Object pathAttr = action.fields().get("path");
            String pathStr = pathAttr == null ? null : pathAttr.toString();
            if (settings.enabled() && pathStr != null && !pathStr.isBlank()
                    && settings.pathMatches(pathStr)) {
                List<Artifact> pathMatches = beansByName.getOrDefault(pathStr, List.of());
                // typeAttr=null on the path-tier link so its reason reflects the
                // path convention (the Struts `type` failed to match and would be
                // misleading in the link reason); the convention is named on the
                // evidence reason below.
                if (pathMatches.size() == 1) {
                    links.add(buildLink(action, pathMatches.get(0), null, Confidence.INFERRED,
                            "Struts action backed by Spring bean — action-path/bean-name convention"));
                    continue;
                }
                if (pathMatches.size() >= 2) {
                    List<Artifact> sorted = new ArrayList<>(pathMatches);
                    sorted.sort((a, b) -> a.id().compareTo(b.id()));
                    Artifact picked = sorted.get(0);
                    List<String> rejected = sorted.stream().skip(1).map(Artifact::id).toList();
                    sink.accept(ambiguousPathDiagnostic(action, pathStr, picked.id(), rejected));
                    links.add(buildLink(action, picked, null, Confidence.INFERRED,
                            "Struts action backed by Spring bean — action-path/bean-name convention"));
                    continue;
                }
                // Pattern matched but no bean by that name — fall through to unresolved.
            }

            // ALL tiers returned zero — emit unresolved diagnostic exactly once.
            sink.accept(unresolvedDiagnostic(action, typeStr, nameStr));
        }
        return links;
    }

    private static Link buildLink(Artifact action, Artifact bean, String typeAttr, Confidence confidence,
                                  String reason) {
        Evidence evidence = new Evidence(PRODUCER, action.sourceLocation(),
                firstEvidenceLine(action), firstEvidenceLine(action),
                "", reason, confidence, EvidencePrecision.EXACT_LINE);
        String linkId = action.id() + ":" + LINK_TYPE + ":" + bean.id();
        Map<String, Object> fields = Map.of();
        String fullReason = typeAttr == null
                ? "Action " + action.id() + " backed by Spring bean " + bean.id()
                : "Action " + action.id() + " with type " + typeAttr + " backed by Spring bean " + bean.id();
        return new Link(linkId, action.id(), bean.id(), LINK_TYPE, confidence, fullReason, fields,
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private static Diagnostic ambiguousDiagnostic(Artifact action, String typeAttr, String pickedBeanId,
                                                  List<String> rejected) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("actionId", action.id());
        if (typeAttr != null) details.put("type", typeAttr);
        details.put("pickedBeanId", pickedBeanId);
        details.put("rejectedBeanIds", rejected);
        return new Diagnostic(DIAGNOSTIC_AMBIGUOUS, DiagnosticSeverity.WARN,
                "Multiple Spring beans match this action's handler class; pick one explicitly or rename to "
                        + "disambiguate.",
                List.of(action.id()), action.sourceLocation(), List.of(),
                "Multiple Spring beans match this action's handler class; pick one explicitly or rename to "
                        + "disambiguate.",
                GENERATION_ID, PRODUCER, details);
    }

    /**
     * Feature 070 — ambiguity diagnostic for the path tier. Same code as
     * {@link #ambiguousDiagnostic} ({@code bean.backs_action_ambiguous}) but with
     * accurate wording/details for an action-path/bean-name collision (the tier-1
     * "handler class" wording and {@code type} detail key would be wrong here).
     */
    private static Diagnostic ambiguousPathDiagnostic(Artifact action, String actionPath,
                                                      String pickedBeanId, List<String> rejected) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("actionId", action.id());
        details.put("actionPath", actionPath);
        details.put("pickedBeanId", pickedBeanId);
        details.put("rejectedBeanIds", rejected);
        String message = "Multiple Spring beans share the action-path name '" + actionPath
                + "'; pick one explicitly or rename to disambiguate.";
        return new Diagnostic(DIAGNOSTIC_AMBIGUOUS, DiagnosticSeverity.WARN, message,
                List.of(action.id()), action.sourceLocation(), List.of(), message,
                GENERATION_ID, PRODUCER, details);
    }

    private static Diagnostic unresolvedDiagnostic(Artifact action, String typeAttr, String nameAttr) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("actionId", action.id());
        if (typeAttr != null) details.put("type", typeAttr);
        if (nameAttr != null) details.put("name", nameAttr);
        return new Diagnostic(DIAGNOSTIC_UNRESOLVED, DiagnosticSeverity.INFO,
                "Struts action " + action.id() + " could not be backed by any Spring bean "
                        + "(no className match AND no id match for action name).",
                List.of(action.id()), action.sourceLocation(), List.of(),
                "Verify the action's type attribute matches a Spring bean's className, or its name "
                        + "attribute matches a bean id.",
                GENERATION_ID, PRODUCER, details);
    }

    private static int firstEvidenceLine(Artifact action) {
        if (action.evidence() == null || action.evidence().isEmpty()) return 1;
        Integer line = action.evidence().get(0).lineStart();
        return line == null ? 1 : line;
    }
}
