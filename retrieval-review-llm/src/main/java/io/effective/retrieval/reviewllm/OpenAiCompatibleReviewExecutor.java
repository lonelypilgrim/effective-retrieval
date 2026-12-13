package io.effective.retrieval.reviewllm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Feature 216 (RC3): the off-by-default {@link ReviewExecutor} over a local OpenAI-compatible chat-completions
 * endpoint (Mellum), using {@code java.net.http}. Discovered via {@code ServiceLoader}; runs ONLY when the
 * runtime decides advisory mode + enabled config. Returns {@code null} on any failure (the runtime degrades to
 * packet-only) — it never throws for a recoverable error and never touches a non-local network.
 *
 * <p>The {@link HttpClient} is injectable so the request/response mapping is unit-tested against an in-process
 * fake server with NO real network.
 */
public final class OpenAiCompatibleReviewExecutor implements ReviewExecutor {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Feature 222 (F5): truncation-awareness clause. The deterministic packet sections are bounded subsets and
     * carry display/pagination metadata (shown, truncated, omittedCount) describing elision, NOT domain totals;
     * the advisory model repeatedly misread that metadata as a domain count. Mirrors {@code roleFocusHint}'s
     * shape: exactly ONE leading space, NO trailing space, so the output-contract clause stays the byte-identical
     * tail. Appended unconditionally for ALL roles (incl. unknown/blank) — the metadata is in every packet (D1).
     */
    static final String TRUNCATION_CLAUSE = " The listed members and callees are a bounded subset; the shown, "
            + "truncated, and omittedCount fields describe elision, not domain totals. Do NOT state any member, "
            + "method, coverage, or uncovered-callee total as a fact; reason only about the artifact IDs "
            + "explicitly listed in the packet.";

    /**
     * Feature 216 (RC3) JSON-array OUTPUT CONTRACT clause; byte-identical to the pre-F4/pre-222 suffix and the
     * tail of every prompt. Begins with a single leading space; nothing is appended after it.
     */
    static final String OUTPUT_CONTRACT_CLAUSE =
            " Respond with ONLY a JSON array of comments, each: "
                    + "{\"dimension\":string,\"severity\":\"info\"|\"warning\",\"message\":string,"
                    + "\"citedIds\":[artifact ids you reference]}. Cite ONLY artifact IDs present in the packet. "
                    + "No prose outside the JSON array.";

    /**
     * Feature 238 (advisory-quality): the four strict directives that the F2 spike proved drive the advisory
     * model toward actionable concerns and away from sycophancy (measured on Mellum via the feature-237
     * scorecard: affirming 33.8%→3.8%, actionable 59.5%→71.8%). Embedded in every built-in per-role default
     * body; a single leading space, no trailing space (the fixed clauses follow). The no-invented-numbers
     * directive aligns with {@link #TRUNCATION_CLAUSE} (which is still appended).
     */
    static final String DIRECTIVES =
            " Report ONLY actionable concerns (defects, risks, gaps, smells); do NOT comment on what is "
                    + "correct, well-designed, or well-tested; if nothing is actionable, return []. Every "
                    + "comment MUST cite at least one artifactId from the packet that substantiates it; if you "
                    + "cannot ground it in the provided facts, omit it. Use severity \"warning\" only for a "
                    + "concrete evidenced defect or risk, and \"info\" for a real but non-blocking observation.";

    private final HttpClient httpClient;

    public OpenAiCompatibleReviewExecutor() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    public OpenAiCompatibleReviewExecutor(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Override
    public String id() {
        return "openai-compatible";
    }

    @Override
    public AdvisoryZone execute(ReviewPacket packet, List<ReviewFragment> fragments,
                                ReviewExecutorConfig config) {
        if (packet == null || config == null || !config.enabled()) {
            return null;
        }
        try {
            String deterministicJson = JSON.writeValueAsString(packet.deterministic());
            String system = systemPrompt(packet.meta() == null ? "" : packet.meta().role(),
                    config.dimensions(), config);
            List<ReviewFragment> all = fragments == null ? List.of() : fragments;
            int total = all.size();
            // Feature 239 (context-fit): on a local-LLM context-overflow 400, retry with a bounded,
            // descending fragment ladder (full -> ~half -> none) so a big-packet role recovers a
            // REDUCED advisory instead of degrading to packet-only. A non-context 400, a non-400, or a
            // transport failure degrades as before (null). Never resend an identical payload.
            int prevSent = -1;
            for (int sent : fragmentLadder(total)) {
                if (sent == prevSent) {
                    continue; // skip a step that does not change the payload (no redundant resend)
                }
                prevSent = sent;
                List<ReviewFragment> subset = sent >= total ? all : all.subList(0, sent);
                String user = "REVIEW PACKET (deterministic graph facts; cite only artifact IDs present "
                        + "here):\n" + deterministicJson + "\n\nCALLER FRAGMENTS:\n"
                        + JSON.writeValueAsString(subset);
                HttpResponse<String> response = postChat(config, system, user);
                if (response.statusCode() / 100 == 2) {
                    List<AdvisoryComment> comments = parseComments(response.body());
                    String producedBy = producedBy(config, system, deterministicJson, sent, total);
                    return new AdvisoryZone(AdvisoryZone.PROVENANCE, producedBy, comments, null,
                            AdvisoryZone.DISCLAIMER, false, 0);
                }
                if (response.statusCode() == 400 && isContextOverflow(response.body())) {
                    continue; // context overflow -> try a smaller fragment set
                }
                return null; // non-context 400 / non-2xx -> degrade to packet-only
            }
            return null; // ladder exhausted (even zero fragments overflowed) -> degrade
        } catch (Exception ex) {
            return null; // degrade to packet-only; never throw for a recoverable failure
        }
    }

    /**
     * Feature 216 (RC3) prompt builder; Feature 221 (F4) adds a per-role one-line focus hint. Package-private
     * so the role + dimensions + role-focus-phrase wiring is unit-testable directly (the JSON-array OUTPUT
     * CONTRACT clause is byte-identical to the pre-F4 prompt). An unknown/blank role gets the generic
     * {@code code-reviewer} label and NO focus hint (prompt unchanged from pre-feature for that case).
     */
    static String systemPrompt(String role, List<String> dimensions) {
        return systemPrompt(role, dimensions, null);
    }

    /**
     * Feature 238 prompt builder. Resolution: a project {@code rolePrompts.<role>} body override (if present
     * and non-blank) ELSE the built-in strict per-role default (which embeds {@link #DIRECTIVES}); the
     * {@code {dimensions}} placeholder is substituted with the (already-resolved) dimension list; then the
     * fixed {@link #TRUNCATION_CLAUSE} + {@link #OUTPUT_CONTRACT_CLAUSE} are ALWAYS machine-appended and are
     * NOT override-reachable (they protect the bounded-subset honesty + the JSON parse contract). An
     * unknown/blank role falls back to the generic strict default (code-reviewer label). {@code dimensions}
     * are NOT resolved here — the runtime ({@code AssembleReviewContextService}) already resolved the
     * precedence and forwarded the winner in {@code config.dimensions()}.
     */
    static String systemPrompt(String role, List<String> dimensions, ReviewExecutorConfig config) {
        String dims = dimensions == null || dimensions.isEmpty() ? "correctness, maintainability"
                : String.join(", ", dimensions);
        String label = role == null || role.isBlank() ? "code-reviewer" : role;
        String body = config == null ? null : config.rolePromptFor(role).orElse(null);
        if (body == null) {
            body = defaultRolePromptBody(label, role);
        }
        body = body.replace("{dimensions}", dims);
        return body + TRUNCATION_CLAUSE + OUTPUT_CONTRACT_CLAUSE;
    }

    /**
     * Feature 238: the built-in strict default prompt BODY (with a {@code {dimensions}} placeholder ER
     * substitutes). Embeds the four {@link #DIRECTIVES} + the role focus hint. The focus hint is derived from
     * the ORIGINAL {@code role} (a blank/unknown role gets NO focus hint — preserving the 221 behaviour),
     * while {@code label} is the display label ({@code code-reviewer} for a blank role). The fixed clauses are
     * NOT part of this body — {@link #systemPrompt} appends them unconditionally.
     */
    static String defaultRolePromptBody(String label, String role) {
        return "You are a " + label
                + ". Review the supplied deterministic packet across these dimensions: {dimensions}."
                + roleFocusHint(role) + DIRECTIVES;
    }

    /**
     * Feature 221 (F4): a one-line role focus hint steering the model's prose toward the role's high-signal
     * facts. Returns {@code ""} (no leading space, no change) for an unknown/blank role label so its prompt is
     * byte-identical to the pre-feature output; otherwise a leading-space sentence with NO trailing space.
     * Feature 222: the following {@code TRUNCATION_CLAUSE} supplies its own single leading space, so the seam
     * stays single-spaced and the byte-identical output contract clause still follows unchanged.
     */
    private static String roleFocusHint(String label) {
        return switch (label) {
            case "test-reviewer" ->
                    " Focus: prioritize uncovered call paths and missing test cases.";
            case "architecture-reviewer" ->
                    " Focus: coupling, layering, and dependency cycles.";
            case "code-reviewer" ->
                    " Focus: correctness and maintainability of the supplied source bodies.";
            default -> "";
        };
    }

    private static List<AdvisoryComment> parseComments(String responseBody) throws Exception {
        JsonNode root = JSON.readTree(responseBody);
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (content.isMissingNode() || !content.isTextual()) {
            return List.of();
        }
        // Feature 217 (F2): de-wrap tool-call/XML markers (Mellum emits <tool_call>…</tool_call>), then a
        // fenced block, then parse robustly. Total: any residual garbage yields an empty list (RC3 contract).
        String text = stripFence(dewrap(content.asText()));
        List<AdvisoryComment> out = new ArrayList<>();
        for (JsonNode node : parseArrayObjects(text)) {
            out.add(toComment(node));
        }
        return out;
    }

    /**
     * Feature 217 (F2): strip leading/trailing XML-ish markup (e.g. {@code <tool_call>…</tool_call>}) some
     * tool-call-tuned models wrap their output in. JSON content starts with {@code [}/{@code &#123;}/a fence,
     * never {@code <}, and a trailing {@code </tag>} only triggers when the whole text ends in {@code >} — so a
     * {@code <…>} inside a JSON string value is never touched.
     */
    private static String dewrap(String text) {
        String t = text.strip();
        while (t.startsWith("<")) {
            int gt = t.indexOf('>');
            if (gt < 0) {
                break;
            }
            t = t.substring(gt + 1).strip();
        }
        while (t.endsWith(">")) {
            int lt = t.lastIndexOf('<');
            if (lt < 0) {
                break;
            }
            t = t.substring(0, lt).strip();
        }
        return t;
    }

    /** Tolerate a single fenced code block around the JSON. */
    private static String stripFence(String text) {
        String t = text.strip();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            int end = t.lastIndexOf("```");
            if (nl >= 0 && end > nl) {
                return t.substring(nl + 1, end).strip();
            }
        }
        return t;
    }

    /**
     * Feature 217 (F2): strict-parse-first, salvage-fallback. A well-formed array parses directly (Jackson
     * handles all escaping). On failure/non-array, salvage every COMPLETE top-level {@code &#123;…&#125;}
     * object — recovering content even when the outer array is UNTERMINATED (the observed Mellum failure).
     */
    private static List<JsonNode> parseArrayObjects(String text) {
        try {
            JsonNode arr = JSON.readTree(text);
            if (arr.isArray()) {
                List<JsonNode> out = new ArrayList<>();
                for (JsonNode node : arr) {
                    if (node.isObject()) {
                        out.add(node);
                    }
                }
                return out;
            }
        } catch (Exception strictFailed) {
            // fall through to salvage
        }
        return salvageObjects(text);
    }

    /**
     * Scan for complete, balanced top-level {@code &#123;…&#125;} objects and re-parse each with Jackson (never
     * hand-unescape). String-literal- and escape-aware so braces/quotes inside a {@code message} value do not
     * mis-close an object. An unbalanced {@code &#123;} is skipped (i++), not aborted, so a stray brace in
     * prose cannot drop a later valid object; a trailing incomplete object yields nothing.
     */
    private static List<JsonNode> salvageObjects(String text) {
        List<JsonNode> out = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            if (text.charAt(i) == '{') {
                int end = matchObject(text, i);
                if (end > 0) {
                    try {
                        JsonNode node = JSON.readTree(text.substring(i, end));
                        if (node.isObject()) {
                            out.add(node);
                        }
                    } catch (Exception ignore) {
                        // not a parseable object; skip it
                    }
                    i = end;
                    continue;
                }
            }
            i++;
        }
        return out;
    }

    /** Index just past the brace that closes the object opened at {@code start}, or -1 if unterminated. */
    private static int matchObject(String s, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        return -1;
    }

    private static AdvisoryComment toComment(JsonNode node) {
        List<String> cited = new ArrayList<>();
        JsonNode ids = node.path("citedIds");
        if (ids.isArray()) {
            for (JsonNode id : ids) {
                if (id.isTextual()) {
                    cited.add(id.asText());
                }
            }
        }
        return new AdvisoryComment(node.path("dimension").asText(""),
                node.path("severity").asText("info"), node.path("message").asText(""), cited);
    }

    private static String chatCompletionsUrl(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank() ? "http://127.0.0.1:8182/" : baseUrl.trim();
        if (!base.endsWith("/")) {
            base = base + "/";
        }
        return base + "v1/chat/completions";
    }

    private static String producedBy(ReviewExecutorConfig config, String system, String deterministicJson) {
        String promptHash = sha256(system + "|" + String.join(",", config.dimensions()));
        String packetHash = sha256(deterministicJson);
        return "model=" + config.model() + ";backend=local;temperature=" + config.temperature()
                + ";promptHash=" + promptHash + ";packetHash=" + packetHash + ";deterministic=false";
    }

    /**
     * Feature 239: provenance with an OPTIONAL context-fit marker. When the context-fit ladder dropped
     * fragments to fit the server window ({@code fragmentsSent < fragmentsTotal}), append
     * {@code ;contextFit=<sent>/<total>} (no silent loss). {@code total} = fragments the executor was
     * HANDED, NOT the service's fragmentManifest total. A full-context success adds NO marker (the
     * common path stays byte-stable).
     */
    private static String producedBy(ReviewExecutorConfig config, String system, String deterministicJson,
                                     int fragmentsSent, int fragmentsTotal) {
        String base = producedBy(config, system, deterministicJson);
        return fragmentsSent < fragmentsTotal
                ? base + ";contextFit=" + fragmentsSent + "/" + fragmentsTotal
                : base;
    }

    /** Feature 239: POST one chat-completions request and return the raw response (no retry here). */
    private HttpResponse<String> postChat(ReviewExecutorConfig config, String system, String user)
            throws java.io.IOException, InterruptedException, com.fasterxml.jackson.core.JsonProcessingException {
        ObjectNode body = JSON.createObjectNode();
        body.put("model", config.model());
        body.put("temperature", config.temperature());
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", system);
        messages.addObject().put("role", "user").put("content", user);
        // Feature 240: opt-in constrained decoding. When OFF (default) the key is OMITTED entirely so the
        // request is byte-identical to today; when ON, request a json_schema-constrained comment array. The
        // feature-217 salvage parser still parses the response (universal path / fallback).
        if (config.constrainedOutput()) {
            body.set("response_format", constrainedResponseFormat());
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(chatCompletionsUrl(config.baseUrl())))
                .timeout(Duration.ofSeconds(Math.max(1, config.timeoutSeconds())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Feature 239: the bounded, descending context-fit ladder of fragment counts to try: full → ~half
     * → none. The caller dedups consecutive equal steps so an empty/size-1 input never resends an
     * identical payload. Bounded to 3 entries.
     */
    static int[] fragmentLadder(int total) {
        return new int[] {total, total / 2, 0};
    }

    /**
     * Feature 240: the OpenAI-compatible {@code response_format} requesting a json_schema-constrained array of
     * advisory comments matching {@link #OUTPUT_CONTRACT_CLAUSE} (dimension, severity info|warning, message,
     * citedIds[]). Built only when {@code constrainedOutput} is enabled; the feature-217 parser still parses
     * the response.
     */
    private static ObjectNode constrainedResponseFormat() {
        ObjectNode comment = JSON.createObjectNode();
        comment.put("type", "object");
        ObjectNode props = comment.putObject("properties");
        props.putObject("dimension").put("type", "string");
        ObjectNode severity = props.putObject("severity");
        severity.put("type", "string");
        ArrayNode sevEnum = severity.putArray("enum");
        sevEnum.add("info");
        sevEnum.add("warning");
        props.putObject("message").put("type", "string");
        ObjectNode cited = props.putObject("citedIds");
        cited.put("type", "array");
        cited.putObject("items").put("type", "string");
        ArrayNode required = comment.putArray("required");
        required.add("dimension");
        required.add("severity");
        required.add("message");
        required.add("citedIds");

        ObjectNode schema = JSON.createObjectNode();
        schema.put("type", "array");
        schema.set("items", comment);

        ObjectNode jsonSchema = JSON.createObjectNode();
        jsonSchema.put("name", "advisory_comments");
        jsonSchema.set("schema", schema);

        ObjectNode responseFormat = JSON.createObjectNode();
        responseFormat.put("type", "json_schema");
        responseFormat.set("json_schema", jsonSchema);
        return responseFormat;
    }

    /**
     * Feature 239: does an HTTP 400 body indicate a context-window overflow? Case-insensitive SUPERSET
     * match on SPECIFIC phrases (NOT the bare token "context"). A false positive only costs a bounded
     * harmless retry; a false negative falls back to the today's packet-only degrade.
     */
    static boolean isContextOverflow(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String low = body.toLowerCase(java.util.Locale.ROOT);
        return low.contains("exceed_context") || low.contains("context_length")
                || low.contains("n_ctx") || low.contains("context window")
                || low.contains("too long") || low.contains("context size");
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d).substring(0, 16);
        } catch (Exception ex) {
            return "0000000000000000";
        }
    }
}
