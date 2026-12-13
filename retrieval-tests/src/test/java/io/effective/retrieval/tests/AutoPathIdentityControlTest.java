package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliJson;
import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.HonestNegativeDelta;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 390 (FR-006 / SC-004 / TQ-007(2)) — the auto-path identity control, on fixtures where the
 * five affected hint codes ACTUALLY FIRE.
 *
 * <p>Three lanes per case, each captured ONCE from the pre-change tree and committed as goldens:
 * {@code service} (a frozen copy of {@code SearchEnvelopeByteIdentityTest.canonical}), {@code json}
 * ({@code SearchArtifactsTool.toPayload} written through {@code CliJson.writeStrict} — this single lane
 * IS both the MCP payload and the CLI {@code --format json} output, because {@code JavaRetrievalCli:483}
 * emits exactly that), and {@code cli} ({@code SearchCommand.render} text).
 *
 * <p>Sited in {@code retrieval-tests} because it is the one test module that sees
 * {@code retrieval-index-lucene}, {@code retrieval-mcp} and {@code retrieval-cli} without a pom change
 * (precedent: {@code Feature091aQueryFilterParityTest}).
 *
 * <p><b>Golden regeneration is FORBIDDEN after the capture commit.</b> The goldens are the referee for
 * "everything outside the five payloads is byte-identical on {@code queryMode=auto}"; a mismatch means
 * the change moved something it must not, never that the golden is wrong. One-time capture:
 * {@code -Der390.regenGoldens=<dir>}.
 *
 * <p><b>Key order is canonicalized before comparison on the json and cli lanes.</b> Found at HEAD
 * while capturing: {@code RefinementHint} stores its payload via {@code Map.copyOf}, whose iteration
 * order is salted per JVM, so the served JSON and CLI text reorder hint payload keys on every server
 * start. The goldens were captured under one salt; comparing raw bytes against them would fail on the
 * next JVM for a reason unrelated to this feature. The service lane is already canonical (TreeMap).
 *
 * <p>Non-vacuity is asserted on every run: each case must emit its named code on BOTH modes. A control
 * on which the three producer sites are absent guards nothing — that is how feature 386's sweep was
 * vacuous on the very path 390 fixes.
 */
class AutoPathIdentityControlTest {

    private static final String GEN = "gen-390";
    private static final String GOLDEN_DIR = "/golden390/";
    private static final String SUBJECT = "java.class:Orchestrator";
    private static final String MEMBER = "java.method:Orchestrator#dispatch()";
    private static final String CALLER = "java.method:Client#run()";
    private static final Set<String> AFFECTED = Set.of(
            SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
            SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
            SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT,
            SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
            SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
    private static final String PLACEHOLDER = "<your original query>";

    @TempDir
    Path tempRoot;

    private record Case(String label, String query, RetrievalControls controls, List<Artifact> artifacts,
                        List<Link> links, String expectedCode) {
    }

    private static List<Case> cases() {
        return List.of(
                new Case("subject-seed-applied", "Orchestrator",
                        controls().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true),
                        memberCorpus(), memberLinks(), SearchDiagnosticCodes.SUBJECT_SEED_APPLIED),
                new Case("subject-seed-no-subject", "service manager",
                        controls().withGraphExpand(true).withSubjectSeed(true).withMemberSeed(true),
                        memberCorpus(), memberLinks(), SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT),
                new Case("recall-floor-applied", "NoSuchOpenmrsMethodXYZ",
                        controls().withRecallFloor(true),
                        floorCorpus(), List.of(), SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED));
    }

    // ------------------------------------------------------------------ the control

    /**
     * The one-time capture (and, pre-change, the self-consistency check). After feature 390 the five
     * payloads legitimately differ from the goldens, so this method only runs when regeneration is
     * requested; the standing referee is {@link #everythingOutsideTheFivePayloadsIsByteIdenticalOnAuto}.
     */
    @Test
    void capturesTheThreeLanesAsGoldensWhenRegenerationIsRequested() throws IOException {
        String regenDir = System.getProperty("er390.regenGoldens");
        org.junit.jupiter.api.Assumptions.assumeTrue(regenDir != null && !regenDir.isBlank(),
                "one-time capture only; the standing control is everythingOutsideTheFivePayloadsIsByteIdenticalOnAuto");
        for (Case c : cases()) {
            RetrievalService service = wired(c);
            AgentNavigationResponse<RankedResult> auto = service.searchArtifactsForAgent(
                    c.query(), null, null, c.controls());
            assertFires(c, auto, "auto");

            Map<String, byte[]> lanes = Map.of(
                    "service", canonical(auto).getBytes(StandardCharsets.UTF_8),
                    "json", jsonLane(auto),
                    "cli", cliLane(c.query(), auto));

            for (Map.Entry<String, byte[]> lane : lanes.entrySet()) {
                Path target = Path.of(regenDir).resolve(c.label() + "." + lane.getKey() + ".golden");
                Files.createDirectories(target.getParent());
                Files.write(target, lane.getValue());
            }
        }
    }

    @Test
    void theSameCasesFireTheirCodesOnQueryModeVerbatimToo() {
        for (Case c : cases()) {
            RetrievalService service = wired(c);
            AgentNavigationResponse<RankedResult> verbatim = service.searchArtifactsForAgent(
                    c.query(), null, null, c.controls().withQueryMode("verbatim"));
            assertFires(c, verbatim, "verbatim");
        }
    }

    private static void assertFires(Case c, AgentNavigationResponse<RankedResult> response, String mode) {
        List<String> reasons = response.refinementHints().stream().map(RefinementHint::reason).toList();
        assertThat(reasons)
                .as("case %s on %s must fire %s (non-vacuity)", c.label(), mode, c.expectedCode())
                .contains(c.expectedCode());
        if (c.label().startsWith("subject-seed")) {
            // member_seed.* fires on the SAME responses (member seed is on), so the subject-seed cases
            // are also the member-seed control -- a separate case was byte-identical (diff gate, TQ-001).
            assertThat(reasons).as("case %s on %s must also fire a member_seed code", c.label(), mode)
                    .containsAnyOf(SearchDiagnosticCodes.MEMBER_SEED_APPLIED, SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
        }
    }

    // ------------------------------------------------------------------ post-change control (T006 / FR-006)

    /**
     * FR-006 as scoped by the spec gate: on {@code queryMode=auto}, every envelope key EXCEPT the five
     * affected payloads is byte-identical to the pre-change golden. The affected payloads are compared
     * separately (FR-011a shape, unchanged sibling keys, and equality with the verbatim lane).
     */
    @Test
    void everythingOutsideTheFivePayloadsIsByteIdenticalOnAuto() throws IOException {
        for (Case c : cases()) {
            AgentNavigationResponse<RankedResult> auto = wired(c).searchArtifactsForAgent(c.query(), null, null, c.controls());
            // Feature 507 (T013): the trailing resolve pointer's lines are validated, then stripped. Feature 516
            // (T015): so is a marked response's summary suffix; the dump omits the grounding, so it is passed.
            String actual = maskAffectedPatches(HonestNegativeDelta.stripFlatHintLines(canonical(auto),
                    auto.queryGrounding() != null));
            String expected = maskAffectedPatches(new String(golden(c.label() + ".service"), StandardCharsets.UTF_8));
            assertThat(actual).as("service lane, case %s, outside the five payloads", c.label()).isEqualTo(expected);

            // Feature 507 (T013): its CLI marker and pointer lines are validated, then stripped.
            String actualCli = maskAffectedCliLines(
                    HonestNegativeDelta.stripCliText(canonicalLane("cli", cliLane(c.query(), auto))));
            String expectedCli = maskAffectedCliLines(canonicalLane("cli", golden(c.label() + ".cli")));
            assertThat(actualCli).as("cli lane, case %s, outside the five hint lines", c.label()).isEqualTo(expectedCli);

            // Feature 507 (T013): stripped (validated) in served key order, before the lane sorts its keys.
            String actualJson = maskAffectedJson(canonicalLane("json", HonestNegativeDelta.strip(
                    new String(jsonLane(auto), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8)));
            String expectedJson = maskAffectedJson(canonicalLane("json", golden(c.label() + ".json")));
            assertThat(actualJson).as("json lane, case %s, outside the five payloads", c.label()).isEqualTo(expectedJson);
        }
    }

    /** FR-011a on the firing fixtures: shape, unchanged sibling keys (vs the golden), and auto == verbatim. */
    @Test
    void theFivePayloadsMatchTheContractAndEqualTheVerbatimLane() throws IOException {
        for (Case c : cases()) {
            RetrievalService service = wired(c);
            AgentNavigationResponse<RankedResult> auto = service.searchArtifactsForAgent(c.query(), null, null, c.controls());
            AgentNavigationResponse<RankedResult> verbatim = service.searchArtifactsForAgent(
                    c.query(), null, null, c.controls().withQueryMode("verbatim"));
            Map<String, Set<String>> goldenKeys = affectedPatchKeysFromGolden(
                    new String(golden(c.label() + ".service"), StandardCharsets.UTF_8));

            for (RefinementHint hint : auto.refinementHints()) {
                if (!AFFECTED.contains(hint.reason())) {
                    continue;
                }
                Map<String, Object> patch = hint.suggestedPatch();
                boolean terms = patch.containsKey("queryTerms");
                boolean placeholder = PLACEHOLDER.equals(patch.get("query"));
                assertThat(terms ^ placeholder).as("%s: queryTerms XOR placeholder", hint.reason()).isTrue();
                if (patch.containsKey("query")) {
                    assertThat(patch.get("query")).as("%s: query is only ever the placeholder", hint.reason())
                            .isEqualTo(PLACEHOLDER);
                }
                if (patch.containsKey("queryTermsOmitted")) {
                    assertThat((Integer) patch.get("queryTermsOmitted")).isGreaterThan(0);
                }
                Set<String> siblings = new java.util.TreeSet<>(patch.keySet());
                siblings.removeAll(Set.of("queryTerms", "queryTermsOmitted", "query"));
                Set<String> goldenSiblings = new java.util.TreeSet<>(goldenKeys.getOrDefault(hint.reason(), Set.of()));
                goldenSiblings.remove("query");
                assertThat(siblings).as("%s: every non-query key is unchanged", hint.reason()).isEqualTo(goldenSiblings);

                RefinementHint twin = verbatim.refinementHints().stream()
                        .filter(h -> h.reason().equals(hint.reason())).findFirst().orElseThrow();
                assertThat(twin.suggestedPatch()).as("%s: auto payload equals the verbatim payload", hint.reason())
                        .isEqualTo(patch);
            }
        }
    }

    private static final Pattern SERVICE_REASON = Pattern.compile("^refinementHints\\[(\\d+)\\]\\.reason=(.*)$");
    private static final Pattern SERVICE_PATCH = Pattern.compile("^refinementHints\\[(\\d+)\\]\\.suggestedPatch=(.*)$");

    /** Replaces the suggestedPatch line of every affected hint with a marker, leaving everything else. */
    private static String maskAffectedPatches(String canonicalText) {
        Map<String, String> reasonByIndex = new LinkedHashMap<>();
        List<String> out = new ArrayList<>();
        for (String line : canonicalText.split("\n", -1)) {
            Matcher r = SERVICE_REASON.matcher(line);
            if (r.matches()) {
                reasonByIndex.put(r.group(1), r.group(2));
            }
            Matcher pm = SERVICE_PATCH.matcher(line);
            if (pm.matches() && AFFECTED.contains(reasonByIndex.get(pm.group(1)))) {
                out.add("refinementHints[" + pm.group(1) + "].suggestedPatch=<masked>");
                continue;
            }
            out.add(line);
        }
        return String.join("\n", out);
    }

    /** Keys of each affected hint's golden payload, parsed from the TreeMap text ({@code {a=1, b=x}}). */
    private static Map<String, Set<String>> affectedPatchKeysFromGolden(String canonicalText) {
        Map<String, String> reasonByIndex = new LinkedHashMap<>();
        Map<String, Set<String>> keys = new LinkedHashMap<>();
        Pattern key = Pattern.compile("(?:^\\{|, )([A-Za-z][A-Za-z0-9]*)=");
        for (String line : canonicalText.split("\n", -1)) {
            Matcher r = SERVICE_REASON.matcher(line);
            if (r.matches()) {
                reasonByIndex.put(r.group(1), r.group(2));
            }
            Matcher pm = SERVICE_PATCH.matcher(line);
            if (pm.matches() && AFFECTED.contains(reasonByIndex.get(pm.group(1)))) {
                Set<String> found = new java.util.TreeSet<>();
                Matcher k = key.matcher(pm.group(2));
                while (k.find()) {
                    found.add(k.group(1));
                }
                keys.put(reasonByIndex.get(pm.group(1)), found);
            }
        }
        return keys;
    }

    /** CLI text: the affected hints print as {@code "  <reason> patch=... effect=..."}; mask those lines. */
    private static String maskAffectedCliLines(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            String trimmed = line.trim();
            boolean affected = AFFECTED.stream().anyMatch(code -> trimmed.startsWith(code + " patch="));
            out.add(affected ? "  <masked>" : line);
        }
        return String.join("\n", out);
    }

    /** JSON lane: blank the suggestedPatch object of every affected hint, structurally. */
    private static String maskAffectedJson(String json) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(json);
            com.fasterxml.jackson.databind.JsonNode hints = root.path("refinementHints");
            if (hints.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode hint : hints) {
                    if (AFFECTED.contains(hint.path("reason").asText())) {
                        ((com.fasterxml.jackson.databind.node.ObjectNode) hint).put("suggestedPatch", "<masked>");
                    }
                }
            }
            return mapper.writeValueAsString(root);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------ FR-013 / SC-003 on the served JSON

    /**
     * Fresh-Opus final review: the CLI's real exposure was {@code --format json}, i.e. exactly the
     * {@code json} lane. Through the REAL producer on {@code queryMode=verbatim}, the served JSON bytes
     * for the same issued terms must not depend on the query's length.
     */
    @Test
    void servedJsonBytesAreFlatInQueryLengthOnVerbatimThroughTheRealProducer() {
        Case c = cases().get(0); // subject-seed-applied: subject_seed.* and member_seed.* fire
        RetrievalService service = wired(c);
        String vocab = "Orchestrator jmeter undertow modcluster failover balancer";
        String shortQuery = vocab;
        StringBuilder longQuery = new StringBuilder();
        while (longQuery.length() < 20_000) {
            longQuery.append(vocab).append(' ');
        }
        RetrievalControls verbatim = c.controls().withQueryMode("verbatim");
        byte[] shortBytes = jsonLane(service.searchArtifactsForAgent(shortQuery, null, null, verbatim));
        byte[] longBytes = jsonLane(service.searchArtifactsForAgent(longQuery.toString().trim(), null, null, verbatim));
        String longJson = new String(longBytes, StandardCharsets.UTF_8);
        assertThat(longJson).contains("subject_seed.applied");
        // The ONE legitimate difference at ~20,000 cp is feature 385's query-bound report (a
        // `query_bound.*` diagnostic plus the `queryBounds` key). It is asserted PRESENT on the long
        // query so the mask below is declared and non-vacuous; everything else -- rows, every hint,
        // pageInfo, continuation -- must be byte-identical.
        assertThat(longJson).contains("query_bound.contains_tier_skipped");
        assertThat(withoutQueryBoundReport(longJson))
                .as("served JSON at ~20,000 cp equals the one at %d cp outside 385's bound report", shortQuery.length())
                .isEqualTo(withoutQueryBoundReport(new String(shortBytes, StandardCharsets.UTF_8)));
    }

    /** Drops feature 385's query-bound report: `query_bound.*` diagnostics and the `queryBounds` key. */
    private static String withoutQueryBoundReport(String json) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.node.ObjectNode root =
                    (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(json);
            root.remove("queryBounds");
            com.fasterxml.jackson.databind.JsonNode diags = root.path("diagnostics");
            if (diags.isArray()) {
                com.fasterxml.jackson.databind.node.ArrayNode kept = mapper.createArrayNode();
                for (com.fasterxml.jackson.databind.JsonNode d : diags) {
                    if (!d.asText().startsWith("query_bound.")) {
                        kept.add(d);
                    }
                }
                root.set("diagnostics", kept);
            }
            return mapper.writeValueAsString(root);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // ------------------------------------------------------------------ key-order canonicalization

    /** service: already canonical; json: recursive key sort; cli: sort each {@code patch={...}} entry list. */
    private static String canonicalLane(String lane, byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        return switch (lane) {
            case "json" -> sortedJson(text);
            case "cli" -> sortedCliPatches(text);
            default -> text;
        };
    }

    private static String sortedJson(String json) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            mapper.configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
            Object tree = mapper.readValue(json, Object.class);
            return mapper.writeValueAsString(sortKeys(tree));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Object sortKeys(Object node) {
        if (node instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sorted.put(String.valueOf(e.getKey()), sortKeys(e.getValue()));
            }
            return sorted;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object o : list) {
                out.add(sortKeys(o));
            }
            return out;
        }
        return node;
    }

    private static final Pattern CLI_PATCH = Pattern.compile("patch=\\{(.*)\\} effect=");

    /** Rewrites every {@code patch={a=1, b=[x, y]}} as its entries sorted by key (depth-0 split on ", "). */
    private static String sortedCliPatches(String text) {
        Matcher m = CLI_PATCH.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            List<String> entries = new ArrayList<>();
            int depth = 0;
            int start = 0;
            String body = m.group(1);
            for (int i = 0; i < body.length(); i++) {
                char ch = body.charAt(i);
                if (ch == '[' || ch == '{') {
                    depth++;
                } else if (ch == ']' || ch == '}') {
                    depth--;
                } else if (depth == 0 && ch == ',' && i + 1 < body.length() && body.charAt(i + 1) == ' ') {
                    entries.add(body.substring(start, i));
                    start = i + 2;
                    i++;
                }
            }
            entries.add(body.substring(start));
            entries.sort(String::compareTo);
            m.appendReplacement(sb, Matcher.quoteReplacement("patch={" + String.join(", ", entries) + "} effect="));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ------------------------------------------------------------------ lanes

    private static byte[] jsonLane(AgentNavigationResponse<RankedResult> response) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        CliJson.writeStrict(new PrintStream(out, true, StandardCharsets.UTF_8),
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD, false));
        return out.toByteArray();
    }

    private static byte[] cliLane(String query, AgentNavigationResponse<RankedResult> response) {
        return new SearchCommand(query, null, null, 0.0, 50, 1 << 20).render(response)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] golden(String label) throws IOException {
        try (InputStream in = AutoPathIdentityControlTest.class.getResourceAsStream(GOLDEN_DIR + label + ".golden")) {
            assertThat(in).as("golden %s must be committed (capture once with -Der390.regenGoldens)", label)
                    .isNotNull();
            return in.readAllBytes();
        }
    }

    // ------------------------------------------------------------------ wiring

    private RetrievalService wired(Case c) {
        Path projectRoot = tempRoot.resolve(c.label());
        try {
            Files.createDirectories(projectRoot);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(c.artifacts(), GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, c.artifacts(), c.links()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, c.artifacts().size(), Map.of(), List.of(), List.of(),
                        "2026-09-07T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of());
    }

    // ------------------------------------------------------------------ corpora (frozen copies)

    /** Frozen copy of {@code RetrievalServiceMemberSeedTest.callerCallsMemberCorpus}. */
    private static List<Artifact> memberCorpus() {
        return List.of(
                artifact(SUBJECT, "java.class", "Orchestrator", "orchestration text"),
                artifact(MEMBER, "java.method", "dispatch", "dispatch text"),
                artifact(CALLER, "java.method", "run", "client invocation text"));
    }

    private static List<Link> memberLinks() {
        return List.of(link(SUBJECT, MEMBER, "declares"), link(CALLER, MEMBER, "calls"));
    }

    /** Frozen copy of {@code RetrievalServiceRecallFloorTest.floorFixture}. */
    private static List<Artifact> floorCorpus() {
        return List.of(
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle", "src/main/java/AccessGuard.java"),
                method("java.method:com.acme.security.AccessGuard#hasPrivilege()", "hasPrivilege",
                        "check privilege lookup method guard", "src/main/java/AccessGuard.java"));
    }

    private static Artifact artifact(String id, String kind, String name, String text) {
        return new Artifact(id, kind, "root", name, "com.example." + name, "summary", text,
                "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture",
                        Confidence.EXACT)));
    }

    private static Artifact method(String id, String name, String searchableText, String sourceLocation) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", name, qualified, "summary " + name,
                searchableText, sourceLocation, Map.of(), "test", GEN,
                List.of(new Evidence("test", sourceLocation, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/Graph.java", 1, 1, "x", "fixture", Confidence.EXACT)));
    }

    // ------------------------------------------------------------------ frozen canonical renderer

    /**
     * FROZEN copy of {@code SearchEnvelopeByteIdentityTest.canonical} (feature 196): a deterministic
     * text rendering of EVERY envelope field, maps key-sorted. Duplicated, not shared, so the goldens
     * captured here cannot drift with later edits to the original.
     */
    static String canonical(AgentNavigationResponse<RankedResult> response) {
        StringBuilder sb = new StringBuilder();
        sb.append("generationId=").append(response.generationId()).append('\n');
        sb.append("summary=").append(response.summary()).append('\n');
        sb.append("truncated=").append(response.truncated()).append('\n');
        sb.append("responseSizeBytes=").append(response.responseSizeBytes()).append('\n');
        sb.append("followupHandles=").append(response.followupHandles()).append('\n');
        sb.append("diagnostics=").append(response.diagnostics()).append('\n');
        ContinuationMetadata cont = response.continuation();
        if (cont == null) {
            sb.append("continuation=null\n");
        } else {
            sb.append("continuation.cursor=").append(cont.cursor()).append('\n');
            sb.append("continuation.offset=").append(cont.offset()).append('\n');
            sb.append("continuation.followupQuery=").append(cont.followupQuery()).append('\n');
            sb.append("continuation.narrowingHints=").append(cont.narrowingHints()).append('\n');
            sb.append("continuation.hasMore=").append(cont.hasMore()).append('\n');
            sb.append("continuation.diagnostics=").append(cont.diagnostics()).append('\n');
        }
        ResponseConfidence confidence = response.responseConfidence();
        sb.append("responseConfidence.highest=").append(confidence.highest()).append('\n');
        sb.append("responseConfidence.lowest=").append(confidence.lowest()).append('\n');
        sb.append("responseConfidence.countsByBand=")
                .append(new TreeMap<>(confidence.countsByBand())).append('\n');
        for (int i = 0; i < response.refinementHints().size(); i++) {
            RefinementHint hint = response.refinementHints().get(i);
            sb.append("refinementHints[").append(i).append("].reason=").append(hint.reason()).append('\n');
            sb.append("refinementHints[").append(i).append("].suggestedPatch=")
                    .append(canonicalPatch(hint.suggestedPatch())).append('\n');
            sb.append("refinementHints[").append(i).append("].expectedEffect=")
                    .append(hint.expectedEffect()).append('\n');
        }
        PageInfo page = response.pageInfo();
        if (page == null) {
            sb.append("pageInfo=null\n");
        } else {
            sb.append("pageInfo.total=").append(page.total()).append('\n');
            sb.append("pageInfo.returned=").append(page.returned()).append('\n');
            sb.append("pageInfo.hasMore=").append(page.hasMore()).append('\n');
            sb.append("pageInfo.omittedCount=").append(page.omittedCount()).append('\n');
            sb.append("pageInfo.cursor=").append(page.cursor()).append('\n');
            sb.append("pageInfo.byteEstimate=").append(page.byteEstimate()).append('\n');
            sb.append("pageInfo.tokenEstimate=").append(page.tokenEstimate()).append('\n');
        }
        for (int i = 0; i < response.data().size(); i++) {
            RankedResult r = response.data().get(i);
            String p = "data[" + i + "].";
            sb.append(p).append("id=").append(r.id()).append('\n');
            sb.append(p).append("artifactId=").append(r.artifactId()).append('\n');
            sb.append(p).append("name=").append(r.name()).append('\n');
            sb.append(p).append("qualifiedName=").append(r.qualifiedName()).append('\n');
            sb.append(p).append("matchPhase=").append(r.matchPhase()).append('\n');
            sb.append(p).append("rank=").append(r.rank()).append('\n');
            sb.append(p).append("score=").append(Double.toString(r.score())).append('\n');
            sb.append(p).append("matchedFields=").append(r.matchedFields()).append('\n');
            sb.append(p).append("sourceLocation=").append(r.sourceLocation()).append('\n');
            sb.append(p).append("evidenceAvailable=").append(r.evidenceAvailable()).append('\n');
            sb.append(p).append("explanation=").append(r.explanation()).append('\n');
            sb.append(p).append("confidence=").append(r.confidence()).append('\n');
            sb.append(p).append("matchedTokens=").append(r.matchedTokens()).append('\n');
            sb.append(p).append("kind=").append(r.kind()).append('\n');
            sb.append(p).append("module=").append(r.module()).append('\n');
            sb.append(p).append("moduleSource=").append(r.moduleSource()).append('\n');
            SourceLocation loc = r.location();
            if (loc == null) {
                sb.append(p).append("location=null\n");
            } else {
                sb.append(p).append("location.path=").append(loc.path()).append('\n');
                sb.append(p).append("location.startLine=").append(loc.startLine()).append('\n');
                sb.append(p).append("location.endLine=").append(loc.endLine()).append('\n');
                sb.append(p).append("location.rangePrecision=").append(loc.rangePrecision()).append('\n');
                sb.append(p).append("location.coordinateSource=").append(loc.coordinateSource()).append('\n');
            }
            sb.append(p).append("contentMatch=").append(r.contentMatch()).append('\n');
        }
        return sb.toString();
    }

    private static String canonicalPatch(Map<String, Object> patch) {
        try {
            return new TreeMap<>(patch).toString();
        } catch (RuntimeException ex) {
            return String.valueOf(patch);
        }
    }
}
