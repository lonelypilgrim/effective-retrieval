package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.metamodel.BaseNodeMetaModel;
import com.github.javaparser.metamodel.JavaParserMetaModel;
import com.github.javaparser.metamodel.PropertyMetaModel;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 486 (TQ-009, FR-006): no production code changes the structure of a tree obtained from the
 * parse service.
 *
 * <p>Cached trees are shared by every extractor of a run, and compaction makes their empty lists one
 * shared, growth-refusing instance. Both are safe only while nobody writes a cached tree: grows a
 * node's lists, re-parents or detaches a node (wrapping it in a new {@code NodeList} does that), or
 * prints with lexical preservation (which registers observers). This scans every production file
 * that mentions {@code com.github.javaparser} and fails on such a call outside the allowlist. Node
 * setters, adders and AST constructor types are taken from the JavaParser node classes themselves
 * (any public {@code set*}/{@code add*}/{@code remove*}/{@code replace*} method that takes a node or
 * node list), so a JavaParser upgrade cannot leave one out (diff gate r1).
 *
 * <p>Comments are stripped before matching, so documentation that names a forbidden call does not
 * count. Node-list writes are matched on a receiver that ends in a node-list getter, with the getter
 * names taken from {@link JavaParserMetaModel} so they cannot drift. A node-list held in a local
 * variable first is not seen; review covers that case.
 */
class AstTreeMutationGuardTest {

    /** Files exempt from every pattern, and why. */
    private static final Map<String, String> ALLOWED_FILES = Map.of(
            "LexerStateReleaser.java", "the parse seam itself: drops token ranges and compacts, before caching");

    /**
     * Every {@code .clone()} in a scanned file, per file, with the exact count and whether the receiver
     * is an AST node. A new clone, of any receiver, fails until it is listed here with its reason.
     */
    private static final Map<String, Integer> ALLOWED_CLONES = Map.of(
            // AST receiver: snapshot clones an initializer expression; CloneVisitor builds fresh,
            // uncompacted nodes, and only the copies' ranges are set. The original is not written.
            "JavaConstantEvaluator.java", 1);

    private static final Pattern CLONE = Pattern.compile("\\.clone\\(\\s*\\)");

    private static final Pattern WRITER_PREFIX = Pattern.compile("set[A-Z]|add[A-Z]|remove[A-Z]|replace[A-Z]");

    /** JDK collection methods of the same shape, matched by the node-list getter pattern instead. */
    private static final java.util.Set<String> COLLECTION_NAMES = java.util.Set.of(
            "addAll", "addFirst", "addLast", "removeAll", "removeIf", "removeFirst", "removeLast", "replaceAll");

    static final List<Pattern> FORBIDDEN = forbiddenPatterns();

    @Test
    void noProductionSourceWritesAParsedTree() throws IOException {
        Path repositoryRoot = Path.of("..").toRealPath();
        List<String> offenders = new ArrayList<>();
        int scanned = 0;

        for (Path source : productionSources(repositoryRoot)) {
            String text = stripComments(Files.readString(source));
            if (!text.contains("com.github.javaparser")) {
                continue;
            }
            scanned++;
            String name = source.getFileName().toString();
            if (ALLOWED_FILES.containsKey(name)) {
                continue;
            }
            offenders.addAll(violations(text, repositoryRoot.relativize(source).toString()));
            int clones = count(CLONE, text);
            int allowed = ALLOWED_CLONES.getOrDefault(name, 0);
            if (clones != allowed) {
                offenders.add(repositoryRoot.relativize(source) + " has " + clones + " .clone() call(s), "
                        + allowed + " allowed: list each new one in ALLOWED_CLONES with its receiver and reason"
                        + " (an AST clone builds fresh nodes; a JDK clone is 'not an AST receiver')");
            }
        }

        assertThat(scanned)
                .as("the scan must have read the production files that use JavaParser; if the working "
                        + "directory changed, the walk finds nothing and the negative below is vacuous")
                .isGreaterThanOrEqualTo(40);
        assertThat(offenders)
                .as("production code writing a parsed tree. Parse-service trees are cached and shared, and "
                        + "compaction shares their empty lists (feature 486 FR-006). Read the annotation or "
                        + "node without wrapping it in a NodeList, clone before changing, or allowlist with a reason.")
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "fromAnnotations(new NodeList<>(annotation), name);",
            "fromAnnotations(new com.github.javaparser.ast.NodeList<>(bean.get()), name);",
            "NodeList.nodeList(annotation);",
            "annotation.setParentNode(other);",
            "type.setAsParentNodeOf(annotation);",
            "type.getAnnotations().add(annotation);",
            "type.getMembers().addFirst(member);",
            "type.getAnnotations().remove(annotation);",
            "type.addOrphanComment(comment);",
            "type.setComment(comment);",
            "type.register(observer);",
            "type.registerForSubtree(observer);",
            "com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(unit);",
            // Diff gate r1 (agy, Opus): setters, adders, constructors, replace/remove, ModifierVisitor.
            "call.setScope(expr);",
            "declaration.setName(name);",
            "method.setBody(block);",
            "type.addAnnotation(annotation);",
            "type.addMember(member);",
            "call.addArgument(expr);",
            "unit.addImport(importDeclaration);",
            "node.replace(other);",
            "node.removeForced();",
            "new MethodCallExpr(expr, \"m\");",
            "new NameExpr(simpleName);",
            "new com.github.javaparser.ast.expr.MethodCallExpr(expr, \"m\");",
            "unit.accept(new ModifierVisitor<Void>() { }, null);"})
    void eachForbiddenCallIsRecognised(String call) {
        String source = "import com.github.javaparser.ast.NodeList;\nclass S { void m() { " + call + " } }";

        assertThat(violations(stripComments(source), "S.java")).as(call).isNotEmpty();
    }

    @Test
    void readsAndCommentsAreNotViolations() {
        String source = """
                import com.github.javaparser.ast.NodeList;
                class S {
                    /** Never write {@code new NodeList<>(annotation)}; see type.getAnnotations().add(x). */
                    void m() {
                        // annotation.setParentNode(other);
                        java.util.List<?> list = java.util.List.of(annotation);
                        int n = type.getAnnotations().size();
                        NodeList<?> empty = new NodeList<>();
                        type.getAnnotations().stream().filter(a -> a.isMarkerAnnotationExpr()).count();
                        String quoted = text.replace("a", "b").replace('c', 'd');
                        builder.replace(0, 1, "x");
                        SimpleName probe = new SimpleName("x");
                        NameExpr fresh = new NameExpr();
                    }
                }
                """;

        assertThat(violations(stripComments(source), "S.java")).isEmpty();
    }

    @Test
    void anUnlistedCloneIsCounted() {
        String source = "class S { int[] a; Object m() { return a.clone(); } }";

        assertThat(count(CLONE, stripComments(source))).isEqualTo(1);
    }

    private static List<String> violations(String text, String where) {
        List<String> found = new ArrayList<>();
        for (Pattern pattern : FORBIDDEN) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                found.add(where + ": " + matcher.group().strip());
            }
        }
        return found;
    }

    private static List<Pattern> forbiddenPatterns() {
        TreeSet<String> getters = new TreeSet<>();
        for (BaseNodeMetaModel model : JavaParserMetaModel.getNodeMetaModels()) {
            for (PropertyMetaModel property : model.getDeclaredPropertyMetaModels()) {
                if (property.isNodeList()) {
                    String name = property.getName();
                    getters.add("get" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
                }
            }
        }
        String nodeListGetter = "\\.(?:" + String.join("|", getters) + ")\\(\\s*\\)\\s*";
        TreeSet<String> writers = new TreeSet<>();
        TreeSet<String> constructed = new TreeSet<>();
        for (BaseNodeMetaModel model : JavaParserMetaModel.getNodeMetaModels()) {
            Class<?> type = model.getType();
            if (!model.isAbstract()) {
                constructed.add(type.getSimpleName());
            }
            for (Method method : type.getMethods()) {
                String name = method.getName();
                if (WRITER_PREFIX.matcher(name).lookingAt() && !COLLECTION_NAMES.contains(name)
                        && takesANode(method)) {
                    writers.add(name);
                }
            }
        }
        return List.of(
                // Wrapping an existing node re-parents it (NodeList.add -> own -> setParentNode).
                Pattern.compile("new\\s+(?:com\\.github\\.javaparser\\.ast\\.)?NodeList\\s*(?:<[^>()]*>)?\\(\\s*[^)\\s]"),
                Pattern.compile("NodeList\\s*\\.\\s*nodeList\\(\\s*[^)\\s]"),
                Pattern.compile("\\.(?:setParentNode|setAsParentNodeOf)\\("),
                Pattern.compile(nodeListGetter + "\\.(?:add|addAll|addFirst|addLast|addBefore|addAfter|set|replace|"
                        + "remove|removeFirst|removeLast|removeIf|removeAll|retainAll|clear|sort|replaceAll)\\("),
                Pattern.compile("\\.(?:addOrphanComment|removeOrphanComment|setComment|setBlockComment|"
                        + "setLineComment|setJavadocComment|removeComment)\\("),
                Pattern.compile("\\.(?:register|registerForSubtree|unregister)\\("),
                Pattern.compile("LexicalPreservingPrinter"),
                // Node writers that take a node: property setters (setScope, setName(SimpleName)...),
                // node-level adders (addAnnotation, addMember...), removeX/replaceX. A setter or adder
                // given an existing node re-parents it; any of them changes a cached tree.
                Pattern.compile("\\.(?:" + String.join("|", writers) + ")\\("),
                // Node.replace(Node) and Node.remove()/removeForced(): one-argument replace (String,
                // StringBuilder and Map replace take two or three) and the no-argument removes.
                Pattern.compile("\\.replace\\(\\s*[^,()\\s][^,()]*\\)"),
                Pattern.compile("\\.removeForced\\("),
                // An AST constructor given an existing node re-parents it; literal and empty arguments
                // build fresh nodes.
                Pattern.compile("new\\s+(?:com\\.github\\.javaparser\\.ast\\.[\\w.]+\\.)?(?:"
                        + String.join("|", constructed) + ")\\s*(?:<[^>()]*>)?\\(\\s*[^)\\s\"]"),
                Pattern.compile("ModifierVisitor"));
    }

    private static boolean takesANode(Method method) {
        for (Class<?> parameter : method.getParameterTypes()) {
            if (Node.class.isAssignableFrom(parameter) || NodeList.class.isAssignableFrom(parameter)
                    || parameter.isArray() && Node.class.isAssignableFrom(parameter.getComponentType())) {
                return true;
            }
        }
        return false;
    }

    private static List<Path> productionSources(Path repositoryRoot) throws IOException {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> modules = Files.list(repositoryRoot)) {
            for (Path module : modules.filter(Files::isDirectory).sorted().toList()) {
                if (module.getFileName().toString().equals("benchmarks")) {
                    continue;
                }
                Path main = module.resolve("src/main/java");
                if (!Files.isDirectory(main)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(main)) {
                    walk.filter(p -> p.toString().endsWith(".java")).sorted().forEach(sources::add);
                }
            }
        }
        return sources;
    }

    /** Drops block and line comments; string contents are kept, so a forbidden call in a string still counts. */
    static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ");
    }

    private static int count(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
