package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.index.ChildIndexLauncher;
import io.effective.retrieval.mcp.index.IndexExecution;
import io.effective.retrieval.mcp.index.IndexIsolationConfig;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Feature 532: shared fixtures for the child-mode tests (T018-T023). */
final class ChildTestSupport {
    static final RetrievalRuntimeFactory FACTORY = RetrievalRuntimeFactory.localDefault();
    static final String CLASS_PATH =
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    static final ObjectMapper JSON = new ObjectMapper();
    /** FR-008's exact exception list: generation ids, timestamps and elapsed times (and the job id they key). */
    private static final Set<String> MASKED_KEYS = Set.of("jobId", "artifactGenerationId", "graphGenerationId",
            "generationId", "requestedAt", "startedAt", "completedAt", "timeInStateSeconds", "elapsedMillis");
    private static final Pattern GENERATED_ID = Pattern.compile(
            "(index-job-|generation-)?[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|gen-[0-9a-zA-Z-]+");

    private ChildTestSupport() {
    }

    static ChildIndexLauncher launcher(Class<?> main, int timeoutSeconds, List<String> javaOptions,
            Consumer<ProcessHandle> onStart) {
        return new ChildIndexLauncher(new IndexIsolationConfig(IndexExecution.CHILD, javaOptions, timeoutSeconds),
                main.getName(), Path.of(System.getProperty("java.home")), CLASS_PATH, System.getenv(),
                ManagementFactory.getRuntimeMXBean().getInputArguments(), flag -> true, physicalMemory())
                .withStartObserver(onStart);
    }

    static long physicalMemory() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getTotalMemorySize();
    }

    /** A small project several plugins read: Java with JAX-RS and Spring stereotypes, a beans XML, a SQL schema. */
    static void writeMultiPluginProject(Path root) throws IOException {
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>\n");
        write(root.resolve("src/main/java/a/Alpha.java"), """
                package a;

                import javax.ws.rs.GET;
                import javax.ws.rs.Path;

                @Path("/alpha")
                public class Alpha {
                    private final Beta beta = new Beta();

                    @GET
                    public String get() {
                        return beta.name();
                    }
                }
                """);
        write(root.resolve("src/main/java/a/Beta.java"), """
                package a;

                import org.springframework.stereotype.Service;

                @Service
                public class Beta {
                    public String name() {
                        return "beta";
                    }
                }
                """);
        write(root.resolve("src/main/resources/applicationContext.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <beans xmlns="http://www.springframework.org/schema/beans">
                    <bean id="alpha" class="a.Alpha"/>
                </beans>
                """);
        write(root.resolve("src/main/resources/schema.sql"),
                "CREATE TABLE alpha_row (id INT PRIMARY KEY, name VARCHAR(40));\n");
    }

    /** {@code count} Java files, so a child run under {@code -Xint} lasts long enough to be interrupted. */
    static void writeLargeJavaProject(Path root, int count) throws IOException {
        write(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>\n");
        for (int i = 0; i < count; i++) {
            StringBuilder body = new StringBuilder("package big;\n\npublic class C" + i + " {\n");
            for (int m = 0; m < 20; m++) {
                body.append("    int m").append(m).append("(int x) {\n        return x + ").append(m)
                        .append(i > 0 ? " + new C" + (i - 1) + "().m" + m + "(x)" : "").append(";\n    }\n");
            }
            write(root.resolve("src/main/java/big/C" + i + ".java"), body.append("}\n").toString());
        }
    }

    static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    static void deleteWorkspace(Path root) throws IOException {
        Path workspace = root.resolve(".effective-retrieval");
        if (!Files.exists(workspace)) {
            return;
        }
        try (var walk = Files.walk(workspace)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    /** The payload as JSON with FR-008's exceptions masked: listed keys, and generated ids inside any string. */
    static String masked(Object payload) {
        JsonNode tree = JSON.valueToTree(payload);
        return mask(tree).toString();
    }

    private static JsonNode mask(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = JSON.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                copy.set(field.getKey(), MASKED_KEYS.contains(field.getKey()) && !field.getValue().isNull()
                        ? TextNode.valueOf("<masked>") : mask(field.getValue()));
            }
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = JSON.createArrayNode();
            array.forEach(element -> copy.add(mask(element)));
            return copy;
        }
        if (node.isTextual()) {
            Matcher matcher = GENERATED_ID.matcher(node.asText());
            return TextNode.valueOf(matcher.replaceAll("<id>"));
        }
        return node;
    }
}
