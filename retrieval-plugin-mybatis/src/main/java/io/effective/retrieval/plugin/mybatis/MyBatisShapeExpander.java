package io.effective.retrieval.plugin.mybatis;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.*;

final class MyBatisShapeExpander {
    private static final int MAX_STEPS = 512;
    private static final int MAX_SHAPES = 32;
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_INCLUDE_DEPTH = 12;
    private static final Pattern IDENTIFIER =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*){0,2}");
    private static final Pattern SIMPLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> SEPARATORS = Set.of(",", "OR", "AND", "UNION", "UNION ALL");
    private static final List<String> WHERE_OVERRIDES = List.of("AND ", "OR ", "AND\n", "OR\n",
            "AND\r", "OR\r", "AND\t", "OR\t");

    private final Declaration declaration;
    private final String databaseId;
    private final Map<String, List<Fragment>> fragments;
    private final Map<String, List<String>> identifiers;
    private final Budget budget;
    private final Cases cases;
    private final Map<String, Optional<MyBatisGuardPredicate.Predicate>> predicates = new HashMap<>();
    private final List<Variant> variants = new ArrayList<>();
    private final Set<String> reasons = new LinkedHashSet<>();
    private final Map<Node, Integer> ordinals = new IdentityHashMap<>();
    private final boolean seed;
    private final Set<Arm> taken = new HashSet<>();
    private MyBatisShapeExpander(Declaration declaration, String databaseId, Map<String, List<Fragment>> fragments,
                                 Map<String, List<String>> identifiers, Budget budget, Cases cases, boolean seed) {
        this.declaration = declaration;
        this.databaseId = databaseId;
        this.fragments = fragments;
        this.identifiers = identifiers;
        this.budget = budget;
        this.cases = cases;
        this.seed = seed;
    }

    static Map<String, List<Fragment>> indexFragments(List<Fragment> fragments) {
        var index = new HashMap<String, List<Fragment>>();
        for (Fragment fragment : fragments) {
            index.computeIfAbsent(fragment.namespace() + "." + fragment.name(), key -> new ArrayList<>())
                    .add(fragment);
        }
        index.replaceAll((key, candidates) -> List.copyOf(candidates));
        return Map.copyOf(index);
    }

    static Expansion expand(Declaration declaration, String databaseId, List<Fragment> fragments,
                            Map<String, List<String>> identifiers) {
        return expand(declaration, databaseId, indexFragments(fragments), identifiers);
    }

    static Expansion expand(Declaration declaration, String databaseId, Map<String, List<Fragment>> fragments,
                            Map<String, List<String>> identifiers) {
        return expand(declaration, databaseId, fragments, identifiers, new Budget());
    }

    static Expansion expand(Declaration declaration, String databaseId, Map<String, List<Fragment>> fragments,
                            Map<String, List<String>> identifiers, Budget budget) {
        return expand(declaration, databaseId, fragments, identifiers, budget, null);
    }

    /**
     * Feature 458: what a database case knows about {@code _databaseId}. A known case is that selector; the default
     * case is any selector outside {@code roster}. {@code null} keeps the 0.2.5 expansion, which prunes nothing.
     */
    record Cases(boolean known, Set<String> roster) {
        Cases {
            roster = Set.copyOf(roster);
        }
    }

    static Expansion expand(Declaration declaration, String databaseId, Map<String, List<Fragment>> fragments,
                            Map<String, List<String>> identifiers, Budget budget, Cases cases) {
        return expand(declaration, databaseId, fragments, identifiers, budget, cases, false);
    }

    /**
     * Feature 459 (FR-005): with {@code seed}, every fan-out takes its first viable alternative and any alternative no
     * earlier shape of this expansion took, so no early arm can spend the whole budget.
     */
    static Expansion expand(Declaration declaration, String databaseId, Map<String, List<Fragment>> fragments,
                            Map<String, List<String>> identifiers, Budget budget, Cases cases, boolean seed) {
        return new MyBatisShapeExpander(declaration, databaseId, fragments, identifiers, budget, cases, seed).expand();
    }

    /** {@code guardSelectors} (feature 458) are the X of simple {@code _databaseId == 'X'} guards on reachable nodes. */
    record FragmentDatabases(Set<String> selectors, boolean complete, Set<String> guardSelectors) {
        FragmentDatabases {
            selectors = Set.copyOf(selectors);
            guardSelectors = Set.copyOf(guardSelectors);
        }
    }

    static FragmentDatabases possibleFragmentDatabases(List<Declaration> declarations,
                                                       Map<String, List<Fragment>> fragments) {
        var selectors = new LinkedHashSet<String>();
        var guards = new LinkedHashSet<String>();
        var budget = new Budget();
        try {
            for (Declaration declaration : declarations) {
                if (declaration.sql() == null) continue;
                var resolver = new MyBatisShapeExpander(declaration, "", fragments, Map.of(), budget, null, false);
                resolver.discoverSelectors(declaration.sql(), new Scope(Map.of(), Set.of()), selectors, guards);
            }
            return new FragmentDatabases(selectors, true, guards);
        } catch (ExpansionLimit limit) {
            return new FragmentDatabases(selectors, false, guards);
        }
    }

    private void discoverSelectors(Node node, Scope scope, Set<String> selectors, Set<String> guards) {
        step();
        if (!node.tag().equals("include")) {
            if (node.tag().equals("if") || node.tag().equals("when")) {
                String test = guardTest(node, scope);
                if ("false".equals(test)) return;
                var predicate = predicate(test);
                if (predicate != null && predicate.path().equals("_databaseId")
                        && predicate.kind() == MyBatisGuardPredicate.Kind.EQUALS
                        && predicate.literal().value() instanceof String selector) {
                    guards.add(selector);
                }
            }
            for (Node child : node.children()) {
                discoverSelectors(child, scope, selectors, guards);
                if (node.tag().equals("choose") && (child.tag().equals("otherwise")
                        || (child.tag().equals("when") && "true".equals(guardTest(child, scope))))) break;
            }
            return;
        }
        String ref = staticProperties(node.attributes().get("refid"), scope);
        if (ref == null || ref.isBlank()) return;
        boolean qualified = ref.indexOf('.') >= 0;
        String key = qualified ? ref : declaration.namespace() + "." + ref;
        if (scope.includes.contains(key) || scope.includes.size() >= MAX_INCLUDE_DEPTH) return;
        Scope nested = includeScope(node, scope, key);
        if (nested == null) return;
        for (Fragment fragment : fragments.getOrDefault(key, List.of())) {
            step();
            if (fragment.databaseId() == null || !withinScope(fragment.body(), qualified)) continue;
            if (!fragment.databaseId().isEmpty()) selectors.add(fragment.databaseId());
            discoverSelectors(fragment.body(), nested, selectors, guards);
        }
    }

    private Expansion expand() {
        if (declaration.unresolvedReason() != null) {
            return new Expansion(List.of(), List.of(declaration.unresolvedReason()));
        }
        if (declaration.sql() == null) return new Expansion(List.of(), List.of("unsupported_sql"));
        try {
            render(declaration.sql(), new Scope(Map.of(), Set.of()), new State(), this::finish);
        } catch (ExpansionLimit limit) {
            reasons.add("variant_limit");
        }
        return new Expansion(variants, new ArrayList<>(reasons));
    }

    private void finish(State state) {
        if (budget.shapes >= MAX_SHAPES || state.output.bytes > MAX_BYTES - budget.bytes) {
            throw new ExpansionLimit();
        }
        budget.shapes++;
        budget.bytes += state.output.bytes;
        var rendered = state.output.materialize();
        variants.add(new Variant(rendered.sql, rendered.segments, state.conditions, false, state.unresolved));
    }

    private void step() {
        if (++budget.steps > MAX_STEPS) throw new ExpansionLimit();
    }

    private void sequence(List<Node> children, int index, Scope scope, State state, Consumer<State> next) {
        if (index == children.size()) {
            next.accept(state);
            return;
        }
        render(children.get(index), scope, state, rendered -> sequence(children, index + 1, scope, rendered, next));
    }

    private void render(Node node, Scope scope, State state, Consumer<State> next) {
        step();
        switch (node.tag()) {
            case "#text" -> {
                state.output.separate();
                String text = sourceProperties(node.text(), scope, false);
                renderText(node, new Rendered(text, List.of(new Segment(0, text.length(), node.origin()))),
                        0, state, next);
            }
            case "annotation_text" -> renderAnnotation(node, state, next);
            case "script", "select", "insert", "update", "delete", "sql" ->
                    sequence(node.children(), 0, scope, state, next);
            case "if" -> guard(node, scope, state, next, next);
            case "choose" -> choose(node, scope, state, next);
            case "include" -> include(node, scope, state, next);
            case "bind" -> bind(node, scope, state, next);
            case "foreach" -> foreach(node, scope, state, next);
            case "where", "set", "trim" -> trim(node, scope, state, next);
            default -> unresolved(node, "unsupported_sql", "dynamic_element", state, next);
        }
    }

    private void guard(Node node, Scope scope, State state, Consumer<State> next, Consumer<State> rejected) {
        String test = guardTest(node, scope);
        if (test == null && !node.attributes().containsKey("test")) {
            unresolved(node, "unsupported_sql", "missing_test", state, next);
            return;
        }
        var predicate = cases == null || "true".equals(test) || "false".equals(test) ? null : predicate(test);
        Boolean decided = null;
        String decidedBy = null;
        if (predicate != null) {
            Boolean selected = state.databaseRebound || !predicate.path().equals("_databaseId")
                    || predicate.kind() != MyBatisGuardPredicate.Kind.EQUALS ? null : databaseEquals(predicate.literal());
            Boolean stored = selected != null ? selected : state.outcomes.get(predicate.key());
            if (stored != null) {
                decided = predicate.outcome(stored);
                decidedBy = selected != null ? "databaseId" : "predicate";
            }
        }
        boolean matchable = !"false".equals(test) && !Boolean.FALSE.equals(decided);
        if (matchable && explore(node, scope, -1, 0, true)) {
            State matched = state.copy();
            outcome(matched, node, predicate, true, decidedBy);
            sequence(node.children(), 0, scope, matched, next);
        }
        if (!"true".equals(test) && !Boolean.TRUE.equals(decided) && explore(node, scope, -1, 1, !matchable)) {
            outcome(state, node, predicate, false, decidedBy);
            rejected.accept(state);
        }
    }

    private void outcome(State state, Node node, MyBatisGuardPredicate.Predicate predicate, boolean matched,
                         String decidedBy) {
        if (predicate != null) {
            state.outcomes.put(predicate.key(), predicate.keyValue(matched));
        }
        condition(state, node, node.tag(), decidedBy == null ? Map.of("outcome", matched)
                : Map.of("outcome", matched, "decidedBy", decidedBy));
    }

    /** FR-001: whether {@code _databaseId == literal} in this case, or {@code null} when the case cannot tell. */
    private Boolean databaseEquals(MyBatisGuardPredicate.Literal literal) {
        if (cases.known()) {
            return literal.value() == null ? Boolean.FALSE
                    : literal.value() instanceof String selector ? selector.equals(databaseId) : null;
        }
        return literal.value() instanceof String selector && cases.roster().contains(selector) ? Boolean.FALSE : null;
    }

    private MyBatisGuardPredicate.Predicate predicate(String test) {
        return test == null ? null
                : predicates.computeIfAbsent(test, text -> Optional.ofNullable(MyBatisGuardPredicate.parse(text)))
                .orElse(null);
    }

    private String guardTest(Node node, Scope scope) {
        String test = staticProperties(node.attributes().get("test"), scope);
        return test == null ? null : test.strip();
    }

    private void choose(Node node, Scope scope, State state, Consumer<State> next) {
        List<Node> arms = node.children().stream().filter(child -> !whitespace(child)).toList();
        boolean otherwise = false;
        for (Node arm : arms) {
            if (otherwise || !(arm.tag().equals("when") || arm.tag().equals("otherwise"))) {
                unresolved(node, "unsupported_sql", "choose_arms", state, next);
                return;
            }
            otherwise = arm.tag().equals("otherwise");
        }
        chooseArm(arms, 0, scope, state, next);
    }

    private void chooseArm(List<Node> arms, int index, Scope scope, State state, Consumer<State> next) {
        if (index == arms.size()) {
            next.accept(state);
            return;
        }
        step();
        Node arm = arms.get(index);
        if (arm.tag().equals("otherwise")) {
            condition(state, arm, "otherwise", Map.of("outcome", true));
            sequence(arm.children(), 0, scope, state, next);
        } else {
            guard(arm, scope, state, next, rejected -> chooseArm(arms, index + 1, scope, rejected, next));
        }
    }

    private void include(Node node, Scope scope, State state, Consumer<State> next) {
        String ref = staticProperties(node.attributes().get("refid"), scope);
        if (ref == null || ref.isBlank()) {
            unresolved(node, "include_unresolved", "missing_or_dynamic_ref", state, next);
            return;
        }
        boolean qualified = ref.indexOf('.') >= 0;
        String key = qualified ? ref : declaration.namespace() + "." + ref;
        if (scope.includes.contains(key) || scope.includes.size() >= MAX_INCLUDE_DEPTH) {
            unresolved(node, "include_unresolved", scope.includes.contains(key) ? "cycle" : "depth_limit", state, next);
            return;
        }
        var named = new ArrayList<Fragment>();
        var defaults = new ArrayList<Fragment>();
        for (Fragment fragment : fragments.getOrDefault(key, List.of())) {
            step();
            if (fragment.databaseId() == null) {
                includeIssue(node, "unresolved_selector", key, List.of(), state, next);
                return;
            }
            if (fragment.databaseId().equals(databaseId)) named.add(fragment);
            else if (fragment.databaseId().isEmpty()) defaults.add(fragment);
        }
        List<Fragment> candidates = named.isEmpty() ? defaults : named;
        if (candidates.size() != 1) {
            includeIssue(node, candidates.isEmpty() ? "missing" : "ambiguous", key, candidates, state, next);
            return;
        }
        Node body = candidates.getFirst().body();
        if (!withinScope(body, qualified)) {
            includeIssue(node, "out_of_scope", key, candidates, state, next);
            return;
        }
        Scope nested = includeScope(node, scope, key);
        if (nested == null) {
            includeIssue(node, "unsafe_property", key, candidates, state, next);
            return;
        }
        if (safeIncludeKey(key)) {
            condition(state, node, "include", Map.of("includeKey", key, "fragmentPath", body.origin().path(),
                    "fragmentLineStart", body.origin().startLine(), "fragmentLineEnd", body.origin().endLine()));
        }
        render(body, nested, state, next);
    }

    private boolean withinScope(Node fragment, boolean qualified) {
        return qualified || fragment.origin().path().equals(declaration.origin().path());
    }

    private Scope includeScope(Node node, Scope scope, String key) {
        var properties = new HashMap<>(scope.properties);
        var declared = new LinkedHashSet<String>();
        for (Node child : node.children()) {
            step();
            if (whitespace(child)) continue;
            String name = child.attributes().get("name");
            String value = staticProperties(child.attributes().get("value"), scope);
            if (!child.tag().equals("property") || name == null || name.isBlank() || value == null
                    || !declared.add(name)) return null;
            properties.put(name, value);
        }
        var includes = new LinkedHashSet<>(scope.includes);
        includes.add(key);
        return new Scope(properties, includes);
    }

    private void includeIssue(Node node, String detail, String key, List<Fragment> candidates, State state,
                              Consumer<State> next) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("reason", "include_unresolved");
        fields.put("detail", detail);
        if (safeIncludeKey(key)) fields.put("includeKey", key);
        if (!candidates.isEmpty()) {
            List<String> paths = candidates.stream().map(f -> f.body().origin().path()).distinct().sorted().toList();
            fields.put("candidatePaths", paths.stream().limit(8).toList());
            if (paths.size() > 8) fields.put("candidatePathsTruncated", true);
        }
        state.output.separate();
        state.output.append(HOLE, node.origin());
        state.unresolved = true;
        reasons.add("include_unresolved");
        condition(state, node, "unresolved", fields);
        next.accept(state);
    }

    private static boolean safeIncludeKey(String key) {
        return key.length() <= 256 && key.matches("[A-Za-z0-9_.$-]+");
    }

    private void bind(Node node, Scope scope, State state, Consumer<State> next) {
        String name = staticProperties(node.attributes().get("name"), scope);
        if (name == null || name.isBlank()) {
            unresolved(node, "unsupported_sql", "binding_name", state, next);
            return;
        }
        // Its value has no bearing on a #{...} parameter. A raw use renders only a source-proven literal (FR-001).
        // MyBatis rebinds "value" to a null or simple-typed parameter before every ${...}, so that name stays unknown.
        String value = SIMPLE_NAME.matcher(name).matches() && !name.equals("value")
                ? literal(staticProperties(node.attributes().get("value"), scope)) : null;
        state.bindings.put(name, new Bound(value, node.origin()));
        rebind(state, name);
        next.accept(state);
    }

    /** FR-001: the text of a quoted OGNL string literal with no escape, or {@code null} for any other value. */
    private static String literal(String value) {
        if (value == null) return null;
        String stripped = value.strip();
        if (stripped.length() < 3) return null;
        char quote = stripped.charAt(0);
        if (quote != '\'' && quote != '"' || stripped.charAt(stripped.length() - 1) != quote) return null;
        String text = stripped.substring(1, stripped.length() - 1);
        return text.indexOf(quote) >= 0 || text.indexOf('\\') >= 0 ? null : text;
    }

    private void foreach(Node node, Scope scope, State state, Consumer<State> next) {
        String collection = staticProperties(node.attributes().get("collection"), scope);
        String open = staticProperties(node.attributes().getOrDefault("open", ""), scope);
        String close = staticProperties(node.attributes().getOrDefault("close", ""), scope);
        String separator = staticProperties(node.attributes().get("separator"), scope);
        StringBuilder body = new StringBuilder();
        for (Node child : node.children()) {
            step();
            if (!child.tag().equals("#text")) {
                unresolved(node, "unsupported_sql", "foreach_body", state, next);
                return;
            }
            body.append(sourceProperties(child.text(), scope, false));
        }
        String rendered = repeatable(collection, open, close, separator) ? parameters(body.toString()) : null;
        if (rendered == null) {
            unresolved(node, "unsupported_sql", "foreach_shape", state, next);
            return;
        }
        // MyBatis removes the item and index bindings after the loop, so a name bound before it reverts to the
        // parameter's value: unknown to a raw use (FR-003), and no longer the outcome a guard recorded.
        for (String variable : new String[] {node.attributes().get("item"), node.attributes().get("index")}) {
            if (variable == null) continue;
            String name = variable.strip();
            state.bindings.computeIfPresent(name, (key, bound) -> new Bound(null, bound.origin()));
            rebind(state, name);
        }
        if (explore(node, scope, -1, 0, true)) {
            State empty = state.copy();
            condition(empty, node, "foreach", Map.of("collectionState", "empty"));
            next.accept(empty);
        }
        if (explore(node, scope, -1, 1, false)) {
            condition(state, node, "foreach", Map.of("collectionState", "nonempty"));
            state.output.separate();
            state.output.append(open + rendered + close, node.origin());
            next.accept(state);
        }
    }

    /**
     * FR-004: a collection, an open and close without tokens, and a separator that joins identical iterations as a
     * list, boolean or set operation, so one iteration names the tables of every nonempty collection.
     */
    private static boolean repeatable(String collection, String open, String close, String separator) {
        return collection != null && !collection.isBlank() && open != null && close != null && separator != null
                && !open.contains("#{") && !open.contains("${") && !close.contains("#{") && !close.contains("${")
                && SEPARATORS.contains(separator.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ENGLISH));
    }

    /** The body with each {@code #{...}} as {@code ?}, or {@code null} unless it is text and parameters only. */
    private static String parameters(String body) {
        if (body.isBlank() || body.contains("${")) return null;
        StringBuilder rendered = new StringBuilder();
        int offset = 0;
        int token;
        while ((token = body.indexOf("#{", offset)) >= 0) {
            int end = tokenEnd(body, token);
            if (end < 0 || token > 0 && body.charAt(token - 1) == '\\') return null;
            rendered.append(body, offset, token).append('?');
            offset = end + 1;
        }
        return rendered.append(body, offset, body.length()).toString();
    }

    /** FR-004: a guard after a rebinding of its root may see another value. */
    private static void rebind(State state, String name) {
        state.outcomes.keySet().removeIf(key -> key.root().equals(name));
        if (name.equals("_databaseId")) state.databaseRebound = true;
    }

    private void trim(Node node, Scope scope, State state, Consumer<State> next) {
        String prefix = node.tag().equals("where") ? "WHERE" : node.tag().equals("set") ? "SET"
                : staticProperties(node.attributes().getOrDefault("prefix", ""), scope);
        String suffix = node.tag().equals("trim")
                ? staticProperties(node.attributes().getOrDefault("suffix", ""), scope) : "";
        List<String> leading = node.tag().equals("where") ? WHERE_OVERRIDES : node.tag().equals("set") ? List.of(",")
                : overrides(node.attributes().getOrDefault("prefixOverrides", ""), scope);
        List<String> trailing = node.tag().equals("set") ? List.of(",") : node.tag().equals("where")
                ? List.of() : overrides(node.attributes().getOrDefault("suffixOverrides", ""), scope);
        if (prefix == null || suffix == null || leading == null || trailing == null) {
            unresolved(node, "unsupported_sql", "trim_shape", state, next);
            return;
        }
        Buffer outer = state.output;
        state.output = new Buffer(false);
        sequence(node.children(), 0, scope, state, rendered -> {
            Rendered inner = rendered.output.materialize();
            rendered.output = outer.copy();
            String trimmed = inner.sql.trim();
            if (!trimmed.isEmpty()) {
                int start = inner.sql.indexOf(trimmed);
                int end = start + trimmed.length();
                String upper = trimmed.toUpperCase(Locale.ENGLISH);
                for (String override : leading) {
                    if (upper.startsWith(override)) {
                        start += override.trim().length();
                        break;
                    }
                }
                for (String override : trailing) {
                    if (upper.endsWith(override) || upper.endsWith(override.trim())) {
                        end -= override.trim().length();
                        break;
                    }
                }
                rendered.output.separate();
                if (!prefix.isEmpty()) rendered.output.append(prefix + " ", node.origin());
                if (end > start) rendered.output.append(inner, start, end);
                if (!suffix.isEmpty()) rendered.output.append(" " + suffix, node.origin());
            }
            next.accept(rendered);
        });
    }

    private List<String> overrides(String value, Scope scope) {
        String resolved = staticProperties(value, scope);
        return resolved == null ? null : Arrays.stream(resolved.split("\\|"))
                .filter(part -> !part.isEmpty()).map(part -> part.toUpperCase(Locale.ENGLISH)).toList();
    }

    private void renderAnnotation(Node node, State state, Consumer<State> next) {
        String text = node.text();
        var segments = new ArrayList<Segment>();
        int offset = 0;
        for (Node piece : node.children()) {
            step();
            if (!text.startsWith(piece.text(), offset)) {
                segments.clear();
                break;
            }
            int end = offset + piece.text().length();
            segments.add(new Segment(offset, end, piece.origin()));
            offset = end;
        }
        if (offset != text.length() || segments.isEmpty()) {
            segments = new ArrayList<>(List.of(new Segment(0, text.length(), node.origin())));
        }
        renderText(node, new Rendered(text, segments), 0, state, next);
    }

    private void renderText(Node node, Rendered input, int offset, State state, Consumer<State> next) {
        String text = input.sql;
        int raw = text.indexOf("${", offset);
        int parameter = text.indexOf("#{", offset);
        int token = raw < 0 ? parameter : parameter < 0 ? raw : Math.min(raw, parameter);
        if (token < 0) {
            state.output.append(input, offset, text.length());
            next.accept(state);
            return;
        }
        step();
        boolean escaped = token > offset && text.charAt(token - 1) == '\\';
        state.output.append(input, offset, escaped ? token - 1 : token);
        if (escaped && token == parameter) {
            state.output.append(input, token, token + 2);
            renderText(node, input, token + 2, state, next);
            return;
        }
        int end = tokenEnd(text, token);
        if (end < 0) {
            hole(node, "unknown_substitution", "unclosed_token", state);
            next.accept(state);
            return;
        }
        if (token == parameter) {
            state.output.append("?", node.origin());
            renderText(node, input, end + 1, state, next);
            return;
        }
        String key = text.substring(token + 2, end);
        Bound bound = escaped ? null : state.bindings.get(key.strip());
        if (bound != null && bound.literal() != null && bound.literal().length() <= MAX_BYTES
                && IDENTIFIER.matcher(bound.literal()).matches()) {
            // FR-002 (a): a binding shadows the parameter, and a literal renders the same text in every execution.
            state.output.append(bound.literal(), bound.origin());
            renderText(node, input, end + 1, state, next);
            return;
        }
        // MyBatis may remove the escape during property expansion and evaluate the raw token at runtime. A bound
        // name anywhere in the key shadows the parameter the configured values describe (FR-002 b).
        List<String> values = escaped || bound != null || shadowed(key, state.bindings) ? List.of()
                : identifiers.getOrDefault(key, List.of());
        if (values.isEmpty() || values.stream().anyMatch(value -> value == null || value.length() > MAX_BYTES
                || !IDENTIFIER.matcher(value).matches())) {
            hole(node, "unknown_substitution", "unresolved_value", state);
            renderText(node, input, end + 1, state, next);
            return;
        }
        Integer chosen = state.choices.get(key);
        if (chosen != null) {
            state.output.append(values.get(chosen), node.origin());
            renderText(node, input, end + 1, state, next);
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            step();
            if (!explore(node, null, token, i, i == 0)) continue;
            State alternative = state.copy();
            alternative.choices.put(key, i);
            condition(alternative, node, "binding", Map.of("key", key, "choice", i));
            alternative.output.append(values.get(i), node.origin());
            renderText(node, input, end + 1, alternative, next);
        }
    }

    /** FR-002 (b): whether any Java identifier in {@code key} is a bound name. */
    private static boolean shadowed(String key, Map<String, Bound> bindings) {
        if (bindings.isEmpty()) return false;
        int i = 0;
        while (i < key.length()) {
            if (!Character.isJavaIdentifierStart(key.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < key.length() && Character.isJavaIdentifierPart(key.charAt(i))) i++;
            if (bindings.containsKey(key.substring(start, i))) return true;
        }
        return false;
    }

    /**
     * FR-005: whether to take {@code alternative} of a fan-out at {@code node} ({@code site} tells apart the
     * substitutions of one text node; {@code scope}'s properties tell apart the includes of one fragment). Without
     * seeding every alternative is taken, before any ordinal is assigned.
     */
    private boolean explore(Node node, Scope scope, int site, int alternative, boolean first) {
        if (!seed) return true;
        var properties = scope == null ? Map.<String, String>of() : scope.properties();
        // Not ||: the first alternative must also be recorded as taken.
        return taken.add(new Arm(branch(node), properties, site, alternative)) | first;
    }

    private int branch(Node node) {
        return ordinals.computeIfAbsent(node, key -> ordinals.size());
    }

    private String staticProperties(String input, Scope scope) {
        return sourceProperties(input, scope, true);
    }

    private String sourceProperties(String input, Scope scope, boolean requireAll) {
        if (input == null || (!requireAll && scope.properties.isEmpty()) || !input.contains("${")) return input;
        StringBuilder resolved = new StringBuilder();
        int offset = 0;
        int token;
        while ((token = input.indexOf("${", offset)) >= 0) {
            step();
            int end = tokenEnd(input, token);
            if (end < 0) {
                if (requireAll) return null;
                break;
            }
            boolean escaped = token > offset && input.charAt(token - 1) == '\\';
            String value = escaped ? null : scope.properties.get(input.substring(token + 2, end));
            if (requireAll && (value == null || value.contains("${"))) return null;
            if (value == null) value = input.substring(token, end + 1);
            if ((long) resolved.length() + token - offset + value.length() > MAX_BYTES) throw new ExpansionLimit();
            resolved.append(input, offset, token).append(value);
            offset = end + 1;
        }
        if ((long) resolved.length() + input.length() - offset > MAX_BYTES) throw new ExpansionLimit();
        return resolved.append(input, offset, input.length()).toString();
    }

    private static int tokenEnd(String input, int token) {
        int depth = 1;
        for (int i = token + 2; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '{') depth++;
            if (ch == '}' && --depth == 0) return i;
        }
        return -1;
    }

    private static boolean whitespace(Node node) {
        return node.tag().equals("#text") && node.text().isBlank();
    }

    private void unresolved(Node node, String reason, String detail, State state, Consumer<State> next) {
        state.output.separate();
        hole(node, reason, detail, state);
        next.accept(state);
    }

    private void hole(Node node, String reason, String detail, State state) {
        state.unresolved = true;
        reasons.add(reason);
        condition(state, node, "unresolved", Map.of("reason", reason, "detail", detail));
        state.output.append(HOLE, node.origin());
    }

    private void condition(State state, Node node, String kind, Map<String, Object> fields) {
        var condition = new LinkedHashMap<>(node.origin().fields());
        condition.put("kind", kind);
        condition.put("branch", branch(node));
        condition.putAll(fields);
        state.conditions.add(Map.copyOf(condition));
    }

    private record Scope(Map<String, String> properties, Set<String> includes) {
    }

    /** A bound name: a source-proven literal's text and its {@code <bind>}, or {@code literal == null} (unknown). */
    private record Bound(String literal, Origin origin) {
    }

    private record Arm(int branch, Map<String, String> properties, int site, int alternative) {
    }

    private static final class State {
        Buffer output = new Buffer();
        final List<Map<String, Object>> conditions = new ArrayList<>();
        final Map<String, Integer> choices = new HashMap<>();
        final Map<String, Bound> bindings = new HashMap<>();
        final Map<MyBatisGuardPredicate.Key, Boolean> outcomes = new HashMap<>();
        boolean databaseRebound;
        boolean unresolved;

        State copy() {
            State copy = new State();
            copy.output = output.copy();
            copy.conditions.addAll(conditions);
            copy.choices.putAll(choices);
            copy.bindings.putAll(bindings);
            copy.outcomes.putAll(outcomes);
            copy.databaseRebound = databaseRebound;
            copy.unresolved = unresolved;
            return copy;
        }
    }

    private record Piece(Piece previous, String text, Origin origin) {
    }

    private record Rendered(String sql, List<Segment> segments) {
    }

    private static final class Buffer {
        final boolean joinWithSpace;
        Piece tail;
        int length;
        int bytes;

        Buffer() {
            this(true);
        }

        Buffer(boolean joinWithSpace) {
            this.joinWithSpace = joinWithSpace;
        }

        Buffer copy() {
            var copy = new Buffer(joinWithSpace);
            copy.tail = tail;
            copy.length = length;
            copy.bytes = bytes;
            return copy;
        }

        void separate() {
            if (joinWithSpace && length > 0) append(" ", null);
        }

        void append(String text, Origin origin) {
            if (text.isEmpty()) return;
            if (text.length() > MAX_BYTES - bytes) throw new ExpansionLimit();
            int size = text.getBytes(StandardCharsets.UTF_8).length;
            if (size > MAX_BYTES - bytes) throw new ExpansionLimit();
            tail = new Piece(tail, text, origin);
            length += text.length();
            bytes += size;
        }

        void append(Rendered rendered, int start, int end) {
            int offset = start;
            for (Segment segment : rendered.segments) {
                int from = Math.max(start, segment.start());
                int to = Math.min(end, segment.end());
                if (from < to) {
                    if (from > offset) append(rendered.sql.substring(offset, from), null);
                    append(rendered.sql.substring(from, to), segment.origin());
                    offset = to;
                }
            }
            if (offset < end) append(rendered.sql.substring(offset, end), null);
        }

        Rendered materialize() {
            var pieces = new ArrayDeque<Piece>();
            for (Piece piece = tail; piece != null; piece = piece.previous) pieces.push(piece);
            var sql = new StringBuilder(length);
            var segments = new ArrayList<Segment>();
            for (Piece piece : pieces) {
                int start = sql.length();
                sql.append(piece.text);
                if (piece.origin == null) continue;
                if (!segments.isEmpty()) {
                    Segment prior = segments.getLast();
                    if (prior.end() == start && prior.origin().equals(piece.origin)) {
                        segments.set(segments.size() - 1, new Segment(prior.start(), sql.length(), prior.origin()));
                        continue;
                    }
                }
                segments.add(new Segment(start, sql.length(), piece.origin));
            }
            return new Rendered(sql.toString(), segments);
        }
    }

    static final class Budget {
        private int steps;
        private int shapes;
        private int bytes;
    }

    private static final class ExpansionLimit extends RuntimeException {
    }
}
