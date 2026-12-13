package contract;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.McpServerMain;
import org.assertj.core.api.Assertions;

public final class ContractSnapshotSupport {
    private static final Pattern ISO_INSTANT = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z");

    private ContractSnapshotSupport() {
    }

    public static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate project root from " + Path.of("").toAbsolutePath());
        }
        return current;
    }

    public static Map<String, Object> orderedMap(Object... entries) {
        if (entries.length % 2 != 0) {
            throw new IllegalArgumentException("entries must be key/value pairs");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put(Objects.toString(entries[i]), entries[i + 1]);
        }
        return map;
    }

    public static List<Map<String, Object>> sortBy(List<Map<String, Object>> rows, String... keys) {
        Comparator<Map<String, Object>> comparator = Comparator.comparing(row -> sortKey(row, keys));
        return rows.stream().sorted(comparator).map(ContractSnapshotSupport::canonicalMap).toList();
    }

    public static Map<String, Object> canonicalMap(Map<String, Object> input) {
        Map<String, Object> sorted = new TreeMap<>(input);
        Map<String, Object> canonical = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            canonical.put(entry.getKey(), canonicalValue(entry.getValue()));
        }
        return canonical;
    }

    public static Object canonicalValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> stringMap = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                stringMap.put(Objects.toString(entry.getKey()), entry.getValue());
            }
            return canonicalMap(stringMap);
        }
        if (value instanceof Collection<?> collection) {
            List<Object> values = new ArrayList<>();
            for (Object item : collection) {
                values.add(canonicalValue(item));
            }
            return values;
        }
        if (value instanceof Path path) {
            return normalizeString(path.toString());
        }
        if (value instanceof String text) {
            return normalizeString(text);
        }
        return value;
    }

    public static String render(Object value) {
        StringBuilder builder = new StringBuilder();
        renderValue(canonicalValue(value), builder, 0);
        return builder.toString().stripTrailing() + "\n";
    }

    public static void assertSnapshot(String contractArea, String expected, Object actual) {
        String rendered = render(actual);
        Assertions.assertThat(rendered)
                .as("contract drift in %s%nexpected:%n%s%nactual:%n%s", contractArea, expected, rendered)
                .isEqualTo(expected);
    }

    public static void assertContainsPath(String contractArea, Map<String, Object> actual, String path) {
        if (!containsPath(actual, path)) {
            throw new AssertionError("contract drift in " + contractArea + ": missing field path " + path
                    + " in " + render(actual));
        }
    }

    public static String normalizeString(String value) {
        String normalized = value.replace("\r\n", "\n").replace("\r", "\n");
        String root = projectRoot().toString();
        normalized = normalized.replace(root, "<PROJECT_ROOT>");
        normalized = ISO_INSTANT.matcher(normalized).replaceAll("<TIMESTAMP>");
        return normalized.replaceAll("generation-[A-Za-z0-9_.:-]+", "generation-<ID>");
    }

    public static List<String> schemaResourceNames() {
        Path schemaRoot = projectRoot().resolve("retrieval-mcp/src/main/resources/mcp/tools");
        try (var stream = Files.list(schemaRoot)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".schema.json"))
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to scan MCP schema resources under " + schemaRoot, ex);
        }
    }

    public static List<PluginToolDescriptor> registeredMcpToolDescriptors() {
        try {
            // Feature 177: the FULL registered surface is the Advanced tier (Core-only registers a 9-tool
            // subset). The schema-resource contract is against the full set of registerable tools.
            var method = McpServerMain.class.getMethod("gatewayForTier", boolean.class);
            method.setAccessible(true);
            Object gateway = method.invoke(null, true);
            var descriptors = gateway.getClass().getMethod("descriptors");
            @SuppressWarnings("unchecked")
            List<PluginToolDescriptor> result = (List<PluginToolDescriptor>) descriptors.invoke(gateway);
            return result.stream()
                    .sorted(Comparator.comparing(PluginToolDescriptor::name))
                    .toList();
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to read registered MCP descriptors", ex);
        }
    }

    public static String readSchema(String fileName) {
        try {
            return Files.readString(projectRoot().resolve("retrieval-mcp/src/main/resources/mcp/tools").resolve(fileName));
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to read MCP schema resource " + fileName, ex);
        }
    }

    private static String sortKey(Map<String, Object> row, String... keys) {
        List<String> parts = new ArrayList<>();
        for (String key : keys) {
            parts.add(Objects.toString(row.get(key), ""));
        }
        return String.join("\u0000", parts);
    }

    private static boolean containsPath(Object value, String path) {
        String[] parts = path.split("\\.");
        Object current = value;
        for (String part : parts) {
            if (!(current instanceof Map<?, ?> map) || !map.containsKey(part)) {
                return false;
            }
            current = map.get(part);
        }
        return true;
    }

    private static void renderValue(Object value, StringBuilder builder, int indent) {
        if (value instanceof Map<?, ?> map) {
            builder.append("{\n");
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                indent(builder, indent + 2);
                builder.append(entry.getKey()).append(": ");
                renderValue(entry.getValue(), builder, indent + 2);
                if (++index < map.size()) {
                    builder.append(",");
                }
                builder.append("\n");
            }
            indent(builder, indent);
            builder.append("}");
            return;
        }
        if (value instanceof Collection<?> collection) {
            builder.append("[\n");
            int index = 0;
            for (Object item : collection) {
                indent(builder, indent + 2);
                renderValue(item, builder, indent + 2);
                if (++index < collection.size()) {
                    builder.append(",");
                }
                builder.append("\n");
            }
            indent(builder, indent);
            builder.append("]");
            return;
        }
        if (value instanceof String text) {
            builder.append('"').append(text.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            return;
        }
        builder.append(value);
    }

    private static void indent(StringBuilder builder, int spaces) {
        builder.append(" ".repeat(spaces));
    }
}
