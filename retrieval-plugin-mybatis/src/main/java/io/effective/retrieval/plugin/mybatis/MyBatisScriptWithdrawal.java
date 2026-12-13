package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Node;
import io.effective.retrieval.plugin.mybatis.MyBatisAnalysis.Origin;
import io.effective.retrieval.plugin.mybatis.MyBatisXmlInputs.AnnotationScript;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Proves narrow losses caused by correcting the annotation script dialect on unchanged SQL. */
final class MyBatisScriptWithdrawal {
    private static final String IDENTIFIER = "[A-Za-z_][A-Za-z_0-9]*";
    private static final Pattern PLAIN = Pattern.compile(IDENTIFIER);
    private static final Pattern QUALIFIED = Pattern.compile("(" + IDENTIFIER + ")\\.(" + IDENTIFIER + ")");
    private static final Pattern SOLE_READ = Pattern.compile("(?i)SELECT\\s+(?:\\*|" + IDENTIFIER
            + ")\\s+FROM\\s+(" + IDENTIFIER + ")(?:\\.(" + IDENTIFIER + "))?");
    private static final Set<String> CHOOSE_ARMS = Set.of("when", "if", "otherwise");
    private static final Set<String> TEXT_TRANSFORMS = Set.of("trim", "where", "set", "foreach");

    private final AnnotationScript script;

    private MyBatisScriptWithdrawal(AnnotationScript script) {
        this.script = script;
    }

    static MyBatisScriptWithdrawal inspect(Artifact old, Artifact next) {
        if (next == null || !(next.fields().get("sql") instanceof String sql) || !sql.startsWith("<script>")
                || !sql.equals(old.fields().get("sql"))
                || !(next.fields().get("mybatis.declaringPath") instanceof String path)
                || !path.equals(old.fields().get("mybatis.declaringPath"))
                || !(old.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> prior)
                || !(next.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> current)
                || !(current.get("origins") instanceof List<?> origins) || origins.size() != 1
                || !origins.equals(prior.get("origins"))
                || !(origins.getFirst() instanceof Map<?, ?> declaration) || !path.equals(declaration.get("path"))
                || declaration.containsKey("databaseSelector") || prior.containsKey("omittedOriginCount")
                || current.containsKey("omittedOriginCount") || "NONE".equals(current.get("mapping"))) {
            return null;
        }
        var parsed = MyBatisXmlInputs.annotationScript(sql, new Origin(path, 1, 1, EvidencePrecision.EXACT_LINE));
        if (parsed == null) {
            return null;
        }
        if (parsed.normalized() == null) {
            return "INCOMPLETE".equals(current.get("coverage")) ? new MyBatisScriptWithdrawal(parsed) : null;
        }
        return "COMPLETE".equals(current.get("coverage"))
                && !contains(parsed.normalized(), null, node -> textMatches(node, value -> value.contains("${")))
                ? new MyBatisScriptWithdrawal(parsed) : null;
    }

    boolean proves(Link prior, Map<String, Link> currentLinks) {
        if (!(prior.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> dependency)
                || !(dependency.get("support") instanceof List<?> supports) || supports.isEmpty()
                || !(dependency.get("omittedSupportCount") instanceof Number omitted) || omitted.intValue() != 0
                || !supports.stream().allMatch(MyBatisScriptWithdrawal::mainParserSupport)) {
            return false;
        }
        if (script.normalized() == null) {
            String declaringPath = script.raw().origin().path();
            return supports.stream().allMatch(sample -> fromRejectedScript((Map<?, ?>) sample, dependency, declaringPath));
        }
        DatabaseTableIdentity old;
        try {
            old = DatabaseTableIdentity.parse(prior.targetId(), "sql");
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String name = old.table().normalized();
        if (old.table().quoted() || !PLAIN.matcher(name).matches()) {
            return false;
        }
        Pattern identifier = Pattern.compile("(?i)(?<![\\p{L}\\p{N}_$])" + name + "(?![\\p{L}\\p{N}_$])");
        // Outside the exact qualifier witness, a transform can synthesize the old identifier.
        Predicate<Node> mayRenderName = node -> TEXT_TRANSFORMS.contains(node.tag())
                || textMatches(node, identifier.asPredicate());
        if ("reads".equals(prior.type()) && supports.stream().allMatch(MyBatisScriptWithdrawal::matchedWhen)
                && !contains(script.normalized(), null, mayRenderName) && ignoredRead(script.raw(), prior.targetId())) {
            return true;
        }
        return old.schema().isMissing() && old.catalog().isMissing()
                && restoredQualifier(script.normalized(), name, mayRenderName, prior, currentLinks);
    }

    private static boolean mainParserSupport(Object sample) {
        return sample instanceof Map<?, ?> witness && "JSQLPARSER".equals(witness.get("provenance"))
                && !witness.containsKey("keyOrder") && witness.get("evidence") instanceof Map<?, ?>;
    }

    private static boolean fromRejectedScript(Map<?, ?> sample, Map<?, ?> dependency, String declaringPath) {
        if (!(sample.get("evidence") instanceof Map<?, ?> evidence) || !(evidence.get("path") instanceof String path)
                || path.isBlank()) {
            return false;
        }
        if (path.equals(declaringPath)
                || dependency.get("sourceInputs") instanceof List<?> inputs && inputs.contains(declaringPath)) {
            return true;
        }
        return sample.get("conditions") instanceof List<?> conditions
                && conditions.stream().anyMatch(condition -> condition instanceof Map<?, ?> include
                        && "include".equals(include.get("kind")) && declaringPath.equals(include.get("path"))
                        && path.equals(include.get("fragmentPath")));
    }

    private static boolean matchedWhen(Object sample) {
        return ((Map<?, ?>) sample).get("conditions") instanceof List<?> conditions
                && conditions.stream().anyMatch(condition -> condition instanceof Map<?, ?> when
                        && "when".equals(when.get("kind")) && Boolean.TRUE.equals(when.get("outcome")));
    }

    private static boolean ignoredRead(Node node, String target) {
        if ("bind".equals(node.tag())) {
            return false;
        }
        boolean choose = "choose".equals(node.tag());
        for (Node child : node.children()) {
            if (!choose || CHOOSE_ARMS.contains(child.tag())) {
                if (ignoredRead(child, target)) return true;
            } else if (child.tag().endsWith(":when")) {
                var query = SOLE_READ.matcher(literal(child));
                if (query.matches()) {
                    var table = query.group(2) == null ? DatabaseTableIdentity.unqualified(query.group(1), "sql")
                            : DatabaseTableIdentity.qualified(null, query.group(1), query.group(2), "sql");
                    if (target.equals(table.id())) return true;
                }
            }
        }
        return false;
    }

    private boolean restoredQualifier(Node node, String name, Predicate<Node> mayRenderName, Link prior,
            Map<String, Link> currentLinks) {
        if ("trim".equals(node.tag()) && node.attributes().keySet().stream().allMatch(
                key -> key.equals("xmlns") || key.startsWith("xmlns:") || key.endsWith(":prefixOverrides"))) {
            var value = QUALIFIED.matcher(literal(node));
            var overrides = node.attributes().entrySet().stream()
                    .filter(entry -> entry.getKey().endsWith(":prefixOverrides") && !entry.getKey().startsWith("xmlns:"))
                    .map(Map.Entry::getValue).toList();
            if (value.matches() && overrides.size() == 1 && value.group(2).equalsIgnoreCase(name)
                    && overrides.getFirst().equalsIgnoreCase(value.group(1) + ".")) {
                String id = DatabaseTableIdentity.qualified(null, value.group(1), value.group(2), "sql").id();
                Link current = currentLinks.get(prior.sourceId() + ":" + prior.type() + ":" + id);
                if (current != null && current.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> dependency
                        && dependency.get("support") instanceof List<?> supports
                        && supports.stream().anyMatch(MyBatisScriptWithdrawal::mainParserSupport)
                        && !contains(script.normalized(), node, mayRenderName)) {
                    return true;
                }
            }
        }
        return node.children().stream().anyMatch(child ->
                restoredQualifier(child, name, mayRenderName, prior, currentLinks));
    }

    private static String literal(Node node) {
        return node.children().size() == 1 && "#text".equals(node.children().getFirst().tag())
                ? node.children().getFirst().text().strip() : "";
    }

    private static boolean textMatches(Node node, Predicate<String> matches) {
        return matches.test(node.text()) || node.attributes().values().stream().anyMatch(matches);
    }

    private static boolean contains(Node node, Node skip, Predicate<Node> matches) {
        return node != skip && (matches.test(node)
                || node.children().stream().anyMatch(child -> contains(child, skip, matches)));
    }
}
