package io.effective.retrieval.mcp.golden;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 498 US3 (FR-008) — a JSON-Schema validator for the keyword subset the served {@code outputSchema}s
 * use, returning WHERE and WHY a document fails rather than a boolean.
 *
 * <p>Supported: {@code type} (incl. {@code number}/{@code integer} and unions), {@code properties},
 * {@code required}, {@code additionalProperties}, {@code items}, {@code min/maxItems}, {@code min/maxLength},
 * {@code minimum}/{@code maximum}, {@code pattern}, {@code enum}, {@code const}, {@code min/maxProperties},
 * {@code oneOf}/{@code anyOf}/{@code allOf}/{@code not}, {@code contains}, and {@code $ref} to
 * {@code #/$defs/} or {@code #/definitions/} of the root. Annotation keywords are ignored. ANY other keyword
 * is reported as {@code unsupported} — a validator that skipped what it does not understand would pass
 * documents it never checked.
 */
public final class SchemaValidator {

    /** One failure: a JSON pointer into the document, the schema keyword that failed, and a detail. */
    public record Violation(String pointer, String keyword, String detail) {
        @Override
        public String toString() {
            return pointer + " [" + keyword + "] " + detail;
        }
    }

    public static final Set<String> SUPPORTED = Set.of("type", "properties", "required", "additionalProperties",
            "items", "minItems", "maxItems", "minLength", "maxLength", "minimum", "maximum", "pattern", "enum",
            "const", "minProperties", "maxProperties", "oneOf", "anyOf", "allOf", "not", "contains", "$ref");

    public static final Set<String> CONTAINERS = Set.of("$defs", "definitions");

    public static final Set<String> ANNOTATIONS = Set.of("description", "title", "default", "examples",
            "$comment", "format", "$schema", "$id");

    private final JsonNode root;

    private SchemaValidator(JsonNode root) {
        this.root = root;
    }

    public static List<Violation> validate(JsonNode schema, JsonNode document) {
        List<Violation> out = new ArrayList<>();
        new SchemaValidator(schema).check(schema, document, "", out);
        return out;
    }

    private void check(JsonNode schema, JsonNode doc, String ptr, List<Violation> out) {
        if (schema.isBoolean()) {
            if (!schema.booleanValue()) {
                out.add(new Violation(ptr, "false", "schema `false` admits nothing"));
            }
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> it = schema.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String k = e.getKey();
            if (!SUPPORTED.contains(k) && !CONTAINERS.contains(k) && !ANNOTATIONS.contains(k)) {
                out.add(new Violation(ptr, "unsupported", "keyword `" + k + "` is not understood"));
            }
        }
        if (schema.has("$ref")) {
            check(resolve(schema.get("$ref").asText(), ptr, out), doc, ptr, out);
        }
        if (schema.has("type") && !typeMatches(schema.get("type"), doc)) {
            out.add(new Violation(ptr, "type", "expected " + schema.get("type") + ", got " + typeOf(doc)));
            return;
        }
        if (schema.has("const") && !numericEquals(schema.get("const"), doc)) {
            out.add(new Violation(ptr, "const", "expected " + schema.get("const") + ", got " + doc));
        }
        if (schema.has("enum")) {
            boolean any = false;
            for (JsonNode v : schema.get("enum")) {
                any |= numericEquals(v, doc);
            }
            if (!any) {
                out.add(new Violation(ptr, "enum", doc + " not in " + schema.get("enum")));
            }
        }
        if (doc.isTextual()) {
            int len = doc.textValue().codePointCount(0, doc.textValue().length());
            if (schema.has("minLength") && len < schema.get("minLength").asInt()) {
                out.add(new Violation(ptr, "minLength", "length " + len));
            }
            if (schema.has("maxLength") && len > schema.get("maxLength").asInt()) {
                out.add(new Violation(ptr, "maxLength", "length " + len));
            }
            if (schema.has("pattern") && !Pattern.compile(schema.get("pattern").asText())
                    .matcher(doc.textValue()).find()) {
                out.add(new Violation(ptr, "pattern", doc.textValue() + " !~ " + schema.get("pattern").asText()));
            }
        }
        if (doc.isNumber()) {
            if (schema.has("minimum") && doc.decimalValue().compareTo(schema.get("minimum").decimalValue()) < 0) {
                out.add(new Violation(ptr, "minimum", doc + " < " + schema.get("minimum")));
            }
            if (schema.has("maximum") && doc.decimalValue().compareTo(schema.get("maximum").decimalValue()) > 0) {
                out.add(new Violation(ptr, "maximum", doc + " > " + schema.get("maximum")));
            }
        }
        if (doc.isObject()) {
            checkObject(schema, doc, ptr, out);
        }
        if (doc.isArray()) {
            checkArray(schema, doc, ptr, out);
        }
        if (schema.has("allOf")) {
            for (JsonNode s : schema.get("allOf")) {
                check(s, doc, ptr, out);
            }
        }
        if (schema.has("anyOf") && matching(schema.get("anyOf"), doc, ptr) == 0) {
            out.add(new Violation(ptr, "anyOf", "no branch matches"));
            out.addAll(closest(schema.get("anyOf"), doc, ptr));
        }
        if (schema.has("oneOf")) {
            int n = matching(schema.get("oneOf"), doc, ptr);
            if (n != 1) {
                out.add(new Violation(ptr, "oneOf", n + " branches match, expected exactly 1"));
                if (n == 0) {
                    out.addAll(closest(schema.get("oneOf"), doc, ptr));
                }
            }
        }
        if (schema.has("not") && passes(schema.get("not"), doc, ptr)) {
            out.add(new Violation(ptr, "not", "document matches the negated schema"));
        }
    }

    private void checkObject(JsonNode schema, JsonNode doc, String ptr, List<Violation> out) {
        if (schema.has("required")) {
            for (JsonNode r : schema.get("required")) {
                if (!doc.has(r.asText())) {
                    out.add(new Violation(ptr, "required", "missing `" + r.asText() + "`"));
                }
            }
        }
        if (schema.has("minProperties") && doc.size() < schema.get("minProperties").asInt()) {
            out.add(new Violation(ptr, "minProperties", doc.size() + " properties"));
        }
        if (schema.has("maxProperties") && doc.size() > schema.get("maxProperties").asInt()) {
            out.add(new Violation(ptr, "maxProperties", doc.size() + " properties"));
        }
        JsonNode props = schema.path("properties");
        JsonNode extra = schema.get("additionalProperties");
        Iterator<Map.Entry<String, JsonNode>> it = doc.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> f = it.next();
            String child = ptr + "/" + escape(f.getKey());
            if (props.has(f.getKey())) {
                check(props.get(f.getKey()), f.getValue(), child, out);
            } else if (extra != null) {
                if (extra.isBoolean() && !extra.booleanValue()) {
                    out.add(new Violation(child, "additionalProperties", "`" + f.getKey() + "` is not declared"));
                } else if (extra.isObject()) {
                    check(extra, f.getValue(), child, out);
                }
            }
        }
    }

    private void checkArray(JsonNode schema, JsonNode doc, String ptr, List<Violation> out) {
        if (schema.has("minItems") && doc.size() < schema.get("minItems").asInt()) {
            out.add(new Violation(ptr, "minItems", doc.size() + " items"));
        }
        if (schema.has("maxItems") && doc.size() > schema.get("maxItems").asInt()) {
            out.add(new Violation(ptr, "maxItems", doc.size() + " items"));
        }
        if (schema.has("items")) {
            JsonNode items = schema.get("items");
            if (items.isArray()) {
                out.add(new Violation(ptr, "unsupported", "tuple-form `items` is not understood"));
            } else {
                for (int i = 0; i < doc.size(); i++) {
                    check(items, doc.get(i), ptr + "/" + i, out);
                }
            }
        }
        if (schema.has("contains")) {
            boolean any = false;
            for (int i = 0; i < doc.size() && !any; i++) {
                any = passes(schema.get("contains"), doc.get(i), ptr + "/" + i);
            }
            if (!any) {
                out.add(new Violation(ptr, "contains", "no item matches"));
            }
        }
    }

    private int matching(JsonNode branches, JsonNode doc, String ptr) {
        int n = 0;
        for (JsonNode b : branches) {
            if (passes(b, doc, ptr)) {
                n++;
            }
        }
        return n;
    }

    /**
     * When no branch matches, the violations of the branch that came CLOSEST (fewest violations, first on a
     * tie) — so a failure inside a {@code oneOf} still names the pointer and keyword that broke it.
     */
    private List<Violation> closest(JsonNode branches, JsonNode doc, String ptr) {
        List<Violation> best = null;
        for (JsonNode b : branches) {
            List<Violation> scratch = new ArrayList<>();
            check(b, doc, ptr, scratch);
            if (best == null || scratch.size() < best.size()) {
                best = scratch;
            }
        }
        return best == null ? List.of() : best;
    }

    private boolean passes(JsonNode schema, JsonNode doc, String ptr) {
        List<Violation> scratch = new ArrayList<>();
        check(schema, doc, ptr, scratch);
        return scratch.isEmpty();
    }

    private JsonNode resolve(String ref, String ptr, List<Violation> out) {
        for (String prefix : List.of("#/$defs/", "#/definitions/")) {
            if (ref.startsWith(prefix)) {
                JsonNode target = root.path(prefix.substring(2, prefix.length() - 1))
                        .path(ref.substring(prefix.length()));
                if (!target.isMissingNode()) {
                    return target;
                }
            }
        }
        out.add(new Violation(ptr, "$ref", "unresolvable `" + ref + "`"));
        return com.fasterxml.jackson.databind.node.BooleanNode.TRUE;
    }

    private static boolean typeMatches(JsonNode type, JsonNode doc) {
        if (type.isArray()) {
            for (JsonNode t : type) {
                if (typeMatches(t, doc)) {
                    return true;
                }
            }
            return false;
        }
        return switch (type.asText()) {
            case "object" -> doc.isObject();
            case "array" -> doc.isArray();
            case "string" -> doc.isTextual();
            case "boolean" -> doc.isBoolean();
            case "null" -> doc.isNull();
            case "number" -> doc.isNumber();
            case "integer" -> doc.isIntegralNumber()
                    || (doc.isNumber() && doc.decimalValue().stripTrailingZeros().scale() <= 0);
            default -> false;
        };
    }

    private static String typeOf(JsonNode doc) {
        if (doc.isIntegralNumber()) {
            return "integer";
        }
        return doc.getNodeType().name().toLowerCase(java.util.Locale.ROOT);
    }

    private static boolean numericEquals(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        return a.equals(b);
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
