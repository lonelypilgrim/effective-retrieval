package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 518 (FR-001, FR-003–FR-005, FR-009a, FR-010) — every served tool, in every reply state its schema
 * allows, sends a reply that validates against the branch of its served output schema the state is bound to.
 *
 * <p>Three things set this guard apart from 399's and 440's:
 * <ul>
 *   <li>It serves through the real {@code tools/call} loop ({@link ServedReplyFixture}), so MADD deferral and
 *       byte bounding apply and deferral branches are observable.</li>
 *   <li>It validates the WHOLE restored reply, nested levels included, against ONE bound branch, and then checks
 *       that a {@code oneOf} admits no second branch. "Matches some branch" is not a pass.</li>
 *   <li>Each state first proves it is the state it claims (its proving fact), so a malformed request or an
 *       unexpected envelope fails loudly instead of passing or producing a spurious finding.</li>
 * </ul>
 */
class ServedReplyConformanceTest {


    /** One failure, as FR-010 names it. */
    record Finding(String state, String pointer, String keyword, String detail) {
        @Override
        public String toString() {
            return state + " " + pointer + " [" + keyword + "] " + detail;
        }
    }

    /** The outcome of serving every applicable state: findings plus the served bytes per state. */
    record Run(List<Finding> findings, Map<String, String> sha256) {
    }

    @Test
    void everyServedReplyValidatesAgainstItsBoundBranch() throws Exception {
        List<ServedReplyStates.State> states = ServedReplyStates.all();
        Run run = run(states, ServedSchemas.served());
        assertThat(run.findings()).as("served replies that fail their own declared schema").isEmpty();
        // TQ-004: no vacuous pass. Every state in the table was served and checked, and the table is not empty.
        assertThat(run.sha256()).as("states served").isNotEmpty().hasSize(states.size());
    }

    /** Serve every applicable state in table order; never stops early, so one run reports every finding. */
    static Run run(List<ServedReplyStates.State> states, ServedSchemas served) throws Exception {
        ServedReplyStates.Context ctx = new ServedReplyStates.Context();
        ctx.values.put("snapshot.path", Files.createTempDirectory("served-reply-518").resolve("snap.zip").toString());
        Path privateRoot = Files.createTempDirectory("served-reply-518-private");
        ctx.values.put("private.root", privateRoot.toString());
        for (Map.Entry<String, String> extra : ServedReplyStates.PRIVATE_EXTRAS.entrySet()) {
            Path file = privateRoot.resolve(extra.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, extra.getValue(), StandardCharsets.UTF_8);
        }
        Path emptyRoot = Files.createTempDirectory("served-reply-518-nojava");
        Files.writeString(emptyRoot.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>"
                + "<groupId>example</groupId><artifactId>nojava</artifactId><version>1</version></project>");
        ctx.values.put("empty.root", emptyRoot.toString());
        ClassLoader stalePlugins = stalePluginLoader();
        List<Finding> findings = new ArrayList<>();
        Map<String, String> bytes = new TreeMap<>();
        Map<String, String> stable = new TreeMap<>();
        Map<String, JsonNode> served518 = new java.util.LinkedHashMap<>();
        try (ClusterRecoveryFixture clusters = new ClusterRecoveryFixture(
                Files.createTempDirectory("served-reply-518-clusters"), true, true, true);
             ClusterRecoveryFixture noClusters = new ClusterRecoveryFixture(
                Files.createTempDirectory("served-reply-518-noclusters"), true, false);
             ServedReplyIndexingFixture indexing = new ServedReplyIndexingFixture(
                Files.createTempDirectory("served-reply-518-indexing"));
             ServedReplyCoverageFixture coverage = new ServedReplyCoverageFixture(
                Files.createTempDirectory("served-reply-518-coverage"));
             ServedReplyCoverageFixture budget = new ServedReplyCoverageFixture(
                Files.createTempDirectory("served-reply-518-budget"), 1);
             ServedReplyBoundaryFixture boundary = new ServedReplyBoundaryFixture(
                Files.createTempDirectory("served-reply-523-boundary"))) {
            McpToolGateway unbound = McpServerMain.gatewayForTier(true);
            SchemaConformanceFixture privateCopy = SchemaConformanceFixture.boundTo(privateRoot);
            String sentinel = null;
            for (ServedReplyStates.State state : states) {
                ServedReplyFixture.Reply reply;
                try {
                    Map<String, Object> request = state.request().apply(ctx);
                    reply = switch (state.fixture()) {
                        case F1 -> ServedReplyFixture.shared(state.tool(), request);
                        case F0 -> ServedReplyFixture.call(unbound, state.tool(), request);
                        case F2 -> ServedReplyFixture.call(clusters.gateway, state.tool(), request);
                        case F2_EMPTY -> ServedReplyFixture.call(noClusters.gateway, state.tool(), request);
                        case PRIVATE -> ServedReplyFixture.call(privateCopy.gateway(), state.tool(), request);
                        case CAPPED -> ServedReplyFixture.call(capped(state.tool(), state.cap()), state.tool(),
                                request);
                        case INDEXING -> ServedReplyFixture.call(indexing.gateway, state.tool(), request);
                        case COVERAGE -> ServedReplyFixture.call(coverage.gateway, state.tool(), request);
                        case BUDGET -> ServedReplyFixture.call(budget.gateway, state.tool(), request);
                        case BOUNDARY -> ServedReplyFixture.call(boundary.gateway, state.tool(), request);
                        case STALE_PLUGIN -> withContextLoader(stalePlugins,
                                () -> ServedReplyFixture.call(unbound, state.tool(), request));
                    };
                } catch (Exception ex) {
                    findings.add(new Finding(state.id(), "", "serve", String.valueOf(ex.getMessage())));
                    continue;
                }
                if (sentinel == null && state.fixture() == ServedReplyStates.Fixture.F1) {
                    sentinel = state.id();
                }
                bytes.put(state.id(), sha256(reply.raw()));
                stable.put(state.id(), sha256(stable(reply.raw())));
                String dump = System.getProperty("served518.dump");
                if (dump != null) {
                    Path file = Path.of(dump, state.tool() + "__" + state.name() + ".json");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, reply.raw(), StandardCharsets.UTF_8);
                }
                findings.addAll(check(state, reply, served));
                served518.put(state.id(), reply.restored());
                state.produces().forEach((key, pointer) -> {
                    JsonNode v = reply.restored().at(pointer);
                    if (v.isValueNode() && !v.isNull()) {
                        ctx.values.put(key, v.asText());
                    }
                });
            }
            // Plan D12: the shared fixture must be unchanged by the run. Re-serve the first F1 state and the
            // clustering-off reply; their bytes must equal the first serving.
            for (ServedReplyStates.State state : states) {
                boolean recheck = state.id().equals(sentinel) || state.id().equals("get_cluster_info/notConfigured");
                if (recheck && bytes.containsKey(state.id())) {
                    String again = sha256(ServedReplyFixture.shared(state.tool(), state.request().apply(ctx)).raw());
                    if (!again.equals(bytes.get(state.id()))) {
                        findings.add(new Finding(state.id(), "", "isolation", "bytes changed during the run"));
                    }
                }
            }
        }
        findings.addAll(notFoundProofsDiscriminate(states, served518));
        findings.sort(java.util.Comparator.comparing(Finding::toString));
        String capture = System.getProperty("served518.bytes");
        if (capture != null) {
            // Plan D10 / T002: one row per served state, recorded before any check, so a red run still captures.
            StringBuilder tsv = new StringBuilder("tool\tstate\tsha256\n");
            stable.forEach((id, sha) -> tsv.append(id.replaceFirst("/", "\t")).append('\t').append(sha).append('\n'));
            Files.writeString(Path.of(capture), tsv.toString(), StandardCharsets.UTF_8);
        }
        return new Run(findings, stable);
    }

    /**
     * Plan D13 (plan gate 2026-12-01T130410Z): a NOT_FOUND state's proof must name something only the not-found
     * family carries, so it must be false on every reply the same tool served for a state that is not NOT_FOUND.
     * A proof that also holds on a success page would let a wrong or ignored request pass as "not found".
     */
    static List<Finding> notFoundProofsDiscriminate(List<ServedReplyStates.State> states, Map<String, JsonNode> replies) {
        List<Finding> out = new ArrayList<>();
        for (ServedReplyStates.State nf : states) {
            if (!nf.kinds().contains(ServedReplyStates.Kind.NOT_FOUND) || !replies.containsKey(nf.id())) {
                continue;
            }
            for (ServedReplyStates.State other : states) {
                JsonNode reply = replies.get(other.id());
                if (reply != null && other.tool().equals(nf.tool())
                        && !other.kinds().contains(ServedReplyStates.Kind.NOT_FOUND) && nf.proof().test(reply)) {
                    out.add(new Finding(nf.id(), "", "proof", "not-found proof (" + nf.proofText()
                            + ") also holds on " + other.id()));
                }
            }
        }
        return out;
    }

    /** Proof first, then the bound branch, then oneOf exclusivity, then the raw Defaults placement. */
    static List<Finding> check(ServedReplyStates.State state, ServedReplyFixture.Reply reply, ServedSchemas served) {
        List<Finding> out = new ArrayList<>();
        JsonNode restored = reply.restored();
        JsonNode schema = served.outputSchema(state.tool());
        List<JsonNode> branches = branches(schema);
        if (restored.isObject() && "invalid_parameters".equals(restored.path("error").asText())
                && !declaresErrorEnvelope(state, branches)) {
            out.add(new Finding(state.id(), "", "request", "invalid_parameters envelope: " + restored));
            return out;
        }
        if (!state.proof().test(restored)) {
            out.add(new Finding(state.id(), "", "proof", "not the claimed state (" + state.proofText() + "): "
                    + abbreviate(reply.raw())));
            return out;
        }
        String kindFailure = kindFailure(state, restored);
        if (kindFailure != null) {
            out.add(new Finding(state.id(), "", "kind", kindFailure + ": " + abbreviate(reply.raw())));
            return out;
        }
        if (state.branch() < 0 || state.branch() >= branches.size()) {
            out.add(new Finding(state.id(), "", "branch", "bound branch " + state.branch() + " of "
                    + branches.size()));
            return out;
        }
        for (SchemaValidator.Violation v : SchemaValidator.validate(withDefs(schema,
                branches.get(state.branch())), restored)) {
            out.add(new Finding(state.id(), v.pointer(), v.keyword(), v.detail()));
        }
        if (state.origin() != null) {
            // read_cached_result's pass-through branch defers to the minting tool's schema: hold the payload to the
            // origin branch that payload is served on (0, or a not-found branch).
            JsonNode originSchema = served.outputSchema(state.origin());
            for (SchemaValidator.Violation v : SchemaValidator.validate(withDefs(originSchema,
                    branches(originSchema).get(state.originBranch())), restored)) {
                out.add(new Finding(state.id(), v.pointer(), v.keyword(), "as " + state.origin() + ": " + v.detail()));
            }
        }
        if (schema.has("oneOf")) {
            for (int i = 0; i < branches.size(); i++) {
                if (i != state.branch()
                        && SchemaValidator.validate(withDefs(schema, branches.get(i)), restored).isEmpty()) {
                    out.add(new Finding(state.id(), "", "oneOf", "also matches branch " + i));
                }
            }
        }
        defaultsPlacement(state, reply.wire(), "", out);
        // A delivered payload's arrays are declared by the ORIGINATING tool's schema (read_cached_result's
        // origin branch only identifies the family).
        JsonNode declaring = state.origin() == null ? withDefs(schema, branches.get(state.branch()))
                : withDefs(served.outputSchema(state.origin()),
                        branches(served.outputSchema(state.origin())).get(state.originBranch()));
        declaredDefaultsArrays(state, reply.wire(), declaring, out);
        return out;
    }

    /**
     * FR-009a (final-gate fold): a top-level {@code <key>Defaults} on the raw reply hoists rows of an array the
     * bound branch must DECLARE. Restore drops the defaults object and merges it into {@code <key>}'s rows, so an
     * undeclared {@code <key>} would only be validated if the branch happened to close its properties.
     */
    static void declaredDefaultsArrays(ServedReplyStates.State state, JsonNode wire, JsonNode branch,
            List<Finding> out) {
        if (!wire.isObject()) {
            return;
        }
        JsonNode declared = branch;
        for (int i = 0; i < 16 && declared.has("$ref"); i++) {
            declared = branch.at(declared.get("$ref").asText().substring(1));
        }
        Iterator<String> names = wire.fieldNames();
        while (names.hasNext()) {
            String key = names.next();
            String array = key.endsWith("Defaults") ? key.substring(0, key.length() - "Defaults".length()) : null;
            if (array != null && wire.path(array).isArray() && !declared.path("properties").has(array)) {
                out.add(new Finding(state.id(), "/" + key, "defaults", "the bound branch does not declare `"
                        + array + "`"));
            }
        }
    }

    /**
     * Plan D13: the generic {@code invalid_parameters} envelope is a request finding, EXCEPT where the tool's own
     * schema declares that envelope as the branch the state is bound to (query_graph's branch 1 carries its
     * not-found) and the reply's code is in the tool's own namespace, which the state's proof then pins.
     * The branch must require {@code error} and {@code tool}, and name the error by {@code code} or by
     * {@code message} (get_tool_docs' branch 5 carries its unknown-tool envelope as error + message + tool), and
     * pin {@code tool} to this tool by {@code const}, so an unpinned branch cannot exempt itself.
     */
    static boolean declaresErrorEnvelope(ServedReplyStates.State state, List<JsonNode> branches) {
        if (state.branch() < 0 || state.branch() >= branches.size()) {
            return false;
        }
        JsonNode branch = branches.get(state.branch());
        List<String> required = new ArrayList<>();
        branch.path("required").forEach(r -> required.add(r.asText()));
        return required.containsAll(List.of("error", "tool"))
                && (required.contains("code") || required.contains("message"))
                && state.tool().equals(branch.path("properties").path("tool").path("const").asText(null));
    }

    /** Plan D3: each kind tag is checked against the reply, not taken on trust. Null when every tag holds. */
    static String kindFailure(ServedReplyStates.State state, JsonNode r) {
        String rows = ServedReplyStates.ROW_KEY.get(state.tool());
        String cursor = ServedReplyStates.CURSOR.get(state.tool());
        for (ServedReplyStates.Kind kind : state.kinds()) {
            String failure = switch (kind) {
                case ROWS -> rows == null || !r.at(rows).isArray() || r.at(rows).isEmpty()
                        ? "ROWS needs a non-empty " + rows : null;
                case ZERO -> rows == null || !r.at(rows).isMissingNode() ? "ZERO needs " + rows + " absent" : null;
                case CLEAN -> r.has("diagnostics") ? "CLEAN needs no diagnostics" : null;
                case DIAG -> !r.path("diagnostics").isArray() || r.path("diagnostics").isEmpty()
                        ? "DIAG needs a diagnostic" : null;
                case PAGE -> cursor == null || !more(r.at(cursor)) ? "PAGE needs " + cursor : null;
                case LAST -> cursor == null || more(r.at(cursor)) ? "LAST needs no " + cursor : null;
                case NOT_FOUND -> null;
            };
            if (failure != null) {
                return failure;
            }
        }
        return null;
    }

    /** A cursor pointer says "more": present, or {@code true} when the pointer is the boolean {@code hasMore}. */
    private static boolean more(JsonNode at) {
        return at.isBoolean() ? at.asBoolean() : !at.isMissingNode() && !at.isNull();
    }

    /** Plan D11: a gateway holding one copy of the tool's descriptor with a small byte cap, delegating to F1. */
    static McpToolGateway capped(String tool, int cap) throws Exception {
        SchemaConformanceFixture f1 = SchemaConformanceFixture.shared();
        var original = f1.gateway().descriptorFor(tool).orElseThrow();
        var small = new io.effective.retrieval.core.api.model.PluginToolDescriptor(original.name(),
                original.description(), original.inputSchemaRef(), original.outputSchemaRef(), cap,
                original.timeoutClass(), original.requiredCapabilities(), original.documentationRefs(),
                original.cliEquivalentStatus(), original.mcpOnlyReason());
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(small, args -> {
            synchronized (f1) {
                return f1.gateway().invoke(tool, args);
            }
        });
        return gateway;
    }

    /** The default cap of a CAPPED state (a state may set its own; see {@code ServedReplyStates.B#cap}). */
    static final int CAP = 256;

    /** A loader adding a stale {@code META-INF/services} provider line on top of the current one. */
    static ClassLoader stalePluginLoader() throws Exception {
        Path dir = Files.createTempDirectory("served-reply-518-stale-plugin");
        Path services = dir.resolve("META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin");
        Files.createDirectories(services.getParent());
        Files.writeString(services, "example.NoSuchPlugin518\n", StandardCharsets.UTF_8);
        return new java.net.URLClassLoader(new java.net.URL[] {dir.toUri().toURL()},
                Thread.currentThread().getContextClassLoader());
    }

    interface Call<T> {
        T run() throws Exception;
    }

    static <T> T withContextLoader(ClassLoader loader, Call<T> call) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            return call.run();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** FR-009a: on the raw reply, every {@code <key>Defaults} object sits beside an array {@code <key>}. */
    static void defaultsPlacement(ServedReplyStates.State state, JsonNode node, String ptr, List<Finding> out) {
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                defaultsPlacement(state, node.get(i), ptr + "/" + i, out);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String key = e.getKey();
            if (key.endsWith("Defaults") && e.getValue().isObject()
                    && !node.path(key.substring(0, key.length() - "Defaults".length())).isArray()
                    && !groupedArtifactDefaults(key, node)) {
                out.add(new Finding(state.id(), ptr + "/" + key, "defaults", "no sibling array "
                        + key.substring(0, key.length() - "Defaults".length())));
            }
            defaultsPlacement(state, e.getValue(), ptr + "/" + key, out);
        }
    }

    /**
     * The one documented placement that is not a sibling: grouped search hoists page-level {@code artifactDefaults}
     * for every {@code files[].artifacts} row (search_artifacts output schema; the server's restore instructions).
     */
    private static boolean groupedArtifactDefaults(String key, JsonNode node) {
        if (!key.equals("artifactDefaults") || !node.path("files").isArray()) {
            return false;
        }
        for (JsonNode file : node.path("files")) {
            if (file.path("artifacts").isArray()) {
                return true;
            }
        }
        return false;
    }

    /** The branches of a served output schema: its {@code oneOf}/{@code anyOf} members, or itself. */
    static List<JsonNode> branches(JsonNode schema) {
        for (String kw : List.of("oneOf", "anyOf")) {
            if (schema.path(kw).isArray()) {
                List<JsonNode> out = new ArrayList<>();
                schema.get(kw).forEach(out::add);
                return out;
            }
        }
        return List.of(schema);
    }

    /** A branch validated alone keeps the root's {@code $defs}/{@code definitions}, so its references resolve. */
    static JsonNode withDefs(JsonNode root, JsonNode branch) {
        if (branch == root || !branch.isObject()) {
            return branch;
        }
        ObjectNode copy = ((ObjectNode) branch).deepCopy();
        for (String container : SchemaValidator.CONTAINERS) {
            if (root.has(container) && !copy.has(container)) {
                copy.set(container, root.get(container));
            }
        }
        return copy;
    }

    /** Per-run values in a served reply (plan D10): two runs of the same tree differ only in these. */
    private static final List<Map.Entry<java.util.regex.Pattern, String>> VOLATILE = List.of(
            Map.entry(java.util.regex.Pattern.compile(
                    "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), "UUID"),
            Map.entry(java.util.regex.Pattern.compile("rh_[A-Za-z0-9_-]+"), "rh_HANDLE"),
            Map.entry(java.util.regex.Pattern.compile("(served-reply-518[a-z-]*|schema-conformance)\\d+"), "$1TMP"),
            Map.entry(java.util.regex.Pattern.compile(
                    "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z"), "TIMESTAMP"),
            Map.entry(java.util.regex.Pattern.compile("\"elapsedMillis\":\\d+"), "\"elapsedMillis\":0"),
            // Opaque cursors encode the generation id (base64), so they vary with it.
            Map.entry(java.util.regex.Pattern.compile("\"(cursor|nextCursor)\":\"[^\"]*\""), "\"$1\":\"CURSOR\""));

    /**
     * Plan D10: the sha256 recorded for byte identity is taken over the reply with its per-run values masked
     * (generation and job ids, result handles, temp roots, timestamps, elapsed time, generation-bearing cursors).
     * Two identical runs of the same tree then agree; anything else that changes is a real change.
     */
    static String stable(String raw) {
        String out = raw;
        for (Map.Entry<java.util.regex.Pattern, String> v : VOLATILE) {
            out = v.getKey().matcher(out).replaceAll(v.getValue());
        }
        return out;
    }

    static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String abbreviate(String raw) {
        return raw.length() <= 240 ? raw : raw.substring(0, 240) + "…";
    }
}
