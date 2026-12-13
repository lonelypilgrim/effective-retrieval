package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 377 / ROADMAP {@code #264} (FR-020..FR-021, SC-010) — docs mode now carries the same
 * response-level {@code diagnostics} list and tools mode already carry.
 *
 * <p><b>Why this half is fourth and not first.</b> Before {@code #262} landed, docs mode read a
 * {@code static final} map and performed <b>no discovery at all</b>, so a {@code diagnostics} field
 * would have shipped permanently empty — the inert mechanism features 371 and 372 each shipped once.
 * FR-021 says an always-empty declared field is a defect, not a partial delivery. The field became
 * real only once docs mode started reading discovery output.
 *
 * <p><b>Three hops, three separate reds, because one green cannot cover three.</b>
 * {@link #docsFromLegs()} exercises the {@code docsFrom} seam; {@link #theEnvelopeForwardsDiagnostics()}
 * exercises {@code McpServerMain.docsEnvelope}, which the seam's green says nothing about (the seam
 * goes green the moment the seam exists, with the envelope unchanged and no {@code diagnostics}
 * anywhere in the served JSON); and {@link #theSchemaDeclaresDocsModeDiagnostics()} exercises the
 * declaration, which neither of the other two touches — skipping it would leave a NON-EMPTY
 * {@code diagnostics} shipping undeclared, the invisible-field defect 372 removed from this same tool.
 */
class PluginDocsDiagnosticsTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    private static PluginLifecycleRecord healthy(String pluginId, List<String> docs) {
        return new PluginLifecycleRecord(pluginId, "0.1.0", "[0.1,1.0)", List.of(), List.of(),
                List.of(), docs, "isolated-plugin-classloader-parent-first-core",
                PluginLifecycleState.DOCUMENTATION_REGISTERED, List.of());
    }

    private static PluginLifecycleRecord failed(String pluginId, List<String> docs, String diagnostic) {
        return new PluginLifecycleRecord(pluginId, "0.1.0", "[0.1,1.0)", List.of(), List.of(),
                List.of(), docs, "isolated-plugin-classloader-parent-first-core",
                PluginLifecycleState.FAILED, List.of(diagnostic));
    }

    // ---------------------------------------------------------------------------------------------
    // Hop 1 — the seam (SC-010 legs a/b/c)
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("SC-010: healthy → body and NO diagnostics; peer failed → body AND the codes; self failed → not-found AND the codes")
    void docsFromLegs() {
        // (a) HEALTHY: the body resolves and the list is empty, so Rule 1 omits the key entirely and
        //     the served bytes are what they were before this feature.
        PluginMetadataTools.DocsResponse healthyLeg = tools.docsFrom(
                List.of(healthy("java-source", List.of("overview"))), "java-source", "overview");
        assertThat(healthyLeg.summary().found()).isTrue();
        assertThat(healthyLeg.summary().content())
                .isEqualTo("Java source retrieval model: classes, methods, calls, and invokes.");
        assertThat(healthyLeg.diagnostics())
                .as("FR-020b: nothing to report means the key is absent from the wire, so the healthy "
                        + "path is invisible to every existing consumer")
                .isEmpty();

        // (b) ANOTHER plugin failed: the requested section still resolves, AND the failure travels.
        PluginMetadataTools.DocsResponse peerLeg = tools.docsFrom(
                List.of(healthy("java-source", List.of("overview")),
                        failed("sql-schema", List.of(), "plugin.required_missing:java-source")),
                "java-source", "overview");
        assertThat(peerLeg.summary().found()).isTrue();
        assertThat(peerLeg.summary().content()).isEqualTo(healthyLeg.summary().content());
        assertThat(peerLeg.diagnostics())
                .as("FR-020a: the SAME coded vocabulary list mode emits — no new codes are minted here "
                        + "and no free-form prose string is added")
                .containsExactly("plugin.required_missing:java-source");

        // (c) The requested plugin is lifecycle-FAILED AND advertises no section: an explicit
        //     not-found AND the same non-empty list. A bare not-found here is the "absent data is
        //     indistinguishable from broken data" defect this row exists to close.
        //
        //     NOT the FR-020c load-failure case, and the distinction is load-bearing. Clarification I3
        //     settles "the plugin ITSELF failed" as failed to LOAD -- no descriptor, no record at all --
        //     which this record-list seam structurally cannot express and which
        //     PluginDocsDiscoveryFailureTest owns. A plugin that LOADED but is FAILED and still
        //     authored a section is served that section, with the failure alongside; do not "fix" this
        //     leg into withholding documentation from one.
        PluginMetadataTools.DocsResponse selfLeg = tools.docsFrom(
                List.of(failed("java-source", List.of(), "plugin.required_missing:some-missing-plugin")),
                "java-source", "overview");
        assertThat(selfLeg.summary().found()).isFalse();
        assertThat(selfLeg.summary().content())
                .as("372 FR-005a still holds: the reason travels in `content`")
                .isNotBlank()
                .contains("overview");
        assertThat(selfLeg.diagnostics())
                .containsExactly("plugin.required_missing:some-missing-plugin");
    }

    @Test
    @DisplayName("SC-010: the codes are sorted and de-duplicated, exactly as the roster emits them")
    void diagnosticsAreSortedAndDeduplicated() {
        PluginMetadataTools.DocsResponse response = tools.docsFrom(
                List.of(failed("zeta", List.of(), "plugin.required_missing:zzz"),
                        failed("alpha", List.of(), "plugin.required_missing:aaa"),
                        failed("beta", List.of(), "plugin.required_missing:aaa")),
                "alpha", "overview");

        assertThat(response.diagnostics())
                .containsExactly("plugin.required_missing:aaa", "plugin.required_missing:zzz");
    }

    @Test
    @DisplayName("SC-010: a duplicated plugin id emits plugin.duplicate_id, as list mode does")
    void aDuplicatedPluginIdIsReported() {
        PluginMetadataTools.DocsResponse response = tools.docsFrom(
                List.of(healthy("java-source", List.of("overview")),
                        healthy("java-source", List.of("overview"))),
                "java-source", "overview");

        assertThat(response.diagnostics()).containsExactly("plugin.duplicate_id:java-source");
    }

    @Test
    @DisplayName("the LIVE path is healthy on this classpath, so no golden moves")
    void theLivePathEmitsNoDiagnostics() {
        PluginMetadataTools.DocsResponse live = tools.docsResponse("java-source", "overview");

        assertThat(live.summary().found()).isTrue();
        assertThat(live.diagnostics())
                .as("if this ever becomes non-empty on a clean classpath, every docs-mode golden moves "
                        + "and that is a defect, not a rebaseline")
                .isEmpty();
    }

    // ---------------------------------------------------------------------------------------------
    // Hop 2 — the envelope (T040a). RED until McpServerMain's branch is wired through docsEnvelope.
    // ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("T040a: the envelope FORWARDS a non-empty diagnostics, in both the found and not-found shapes")
    void theEnvelopeForwardsDiagnostics() {
        Object peer = McpServerMain.docsEnvelope(new PluginMetadataTools.DocsResponse(
                new PluginMetadataTools.PluginDocSummary("java-source", "overview", true, "the body"),
                List.of("plugin.required_missing:sql-schema")));
        assertThat(ResponseJson.toJson(peer))
                .as("leg (b) on the wire: the body AND the forwarded list")
                .contains("\"content\":\"the body\"")
                .contains("\"diagnostics\":[\"plugin.required_missing:sql-schema\"]");

        Object self = McpServerMain.docsEnvelope(new PluginMetadataTools.DocsResponse(
                new PluginMetadataTools.PluginDocSummary("java-source", "overview", false, "no such section"),
                List.of("plugin.required_missing:sql-schema")));
        assertThat(ResponseJson.toJson(self))
                .as("leg (c) on the wire: never a BARE not-found for a plugin that failed to load")
                .contains("\"found\":false")
                .contains("\"diagnostics\":[\"plugin.required_missing:sql-schema\"]");
    }

    @Test
    @DisplayName("T040a: a healthy envelope is BYTE-IDENTICAL to the pre-377 record serialization")
    void theHealthyEnvelopeIsByteIdenticalToTheRecord() {
        PluginMetadataTools.PluginDocSummary summary =
                new PluginMetadataTools.PluginDocSummary("java-source", "overview", true, "the body");

        String envelope = ResponseJson.toJson(
                McpServerMain.docsEnvelope(new PluginMetadataTools.DocsResponse(summary, List.of())));

        assertThat(envelope)
                .as("Rule 1 strips the empty map entry, and a LinkedHashMap in record-component order "
                        + "keeps the four existing fields where they were. `Map.of` would be sorted by "
                        + "MapOrderCanonicalizer and a record field would serialize as `diagnostics:[]` "
                        + "— either one moves every docs-mode golden")
                .isEqualTo(ResponseJson.toJson(summary))
                .isEqualTo("{\"pluginId\":\"java-source\",\"sectionId\":\"overview\",\"found\":true,"
                        + "\"content\":\"the body\"}");
    }

    @Test
    @DisplayName("T040a: the SERVED docs-mode branch goes through the envelope, not around it")
    void theServedBranchIsWiredThroughTheEnvelope() throws Exception {
        Object served = McpServerMain.gatewayForTier(true)
                .invoke("get_plugin_info", java.util.Map.of("pluginId", "java-source", "sectionId", "overview"));

        // THE DISCRIMINATING OBSERVATION. The healthy response is byte-identical whichever method the
        // branch calls — that is the point of the envelope — so bytes ALONE cannot pin this hop, and a
        // test that asserted only bytes would stay green with the envelope bypassed. The runtime TYPE
        // can tell them apart: `docsResponse(...).summary()` hands the gateway a PluginDocSummary
        // record, `docsEnvelope(...)` hands it a Map. Reverting T044 turns this red.
        assertThat(served)
                .as("the docs-mode branch must return the ENVELOPE (a Map that Rule 1 can strip), not "
                        + "the record — a record's fields are never stripped, so a diagnostics field on "
                        + "the record would ship `\"diagnostics\":[]` on every healthy response")
                .isInstanceOf(java.util.Map.class)
                .isNotInstanceOf(PluginMetadataTools.PluginDocSummary.class);
        assertThat(new java.util.ArrayList<Object>(((java.util.Map<?, ?>) served).keySet()))
                .containsExactly("pluginId", "sectionId", "found", "content", "diagnostics");
        assertThat(ResponseJson.toJson(served))
                .as("...and the SERVED bytes are unchanged, so no docs-mode golden moves. "
                        + "PluginMetadataTools.pluginDocSummary was DELETED by #262, so the branch has "
                        + "nothing else it could call")
                .isEqualTo("{\"pluginId\":\"java-source\",\"sectionId\":\"overview\",\"found\":true,"
                        + "\"content\":\"Java source retrieval model: classes, methods, calls, and "
                        + "invokes.\"}");
    }

    // ---------------------------------------------------------------------------------------------
    // Hop 3 — the declaration (T040b). RED until the schema is updated.
    // ---------------------------------------------------------------------------------------------

    /**
     * <b>Premise correction, published rather than worked around.</b> {@code tasks.md} asks this to
     * assert "at the docs-mode output node specifically — not a file-wide substring match". There is
     * <b>no per-mode output node</b>: {@code get_plugin_info.schema.json}'s {@code outputSchema} is
     * FLAT, with {@code plugins}, {@code tools}, the four docs-mode fields and one shared
     * {@code diagnostics} all as siblings, and no top-level {@code required} at all. So the existence
     * and shape legs below are already true at HEAD and are <b>CHARACTERIZATION</b>. The leg that
     * actually goes red if the schema is not updated is the {@code outputSchema} description's own
     * enumeration of what docs mode returns — the schema's only statement about per-mode shape.
     */
    @Test
    @DisplayName("T040b: the schema declares docs-mode diagnostics, and does NOT require it")
    void theSchemaDeclaresDocsModeDiagnostics() throws Exception {
        JsonNode output = new ObjectMapper()
                .readTree(getClass().getClassLoader()
                        .getResourceAsStream("mcp/tools/get_plugin_info.schema.json"))
                .path("outputSchema");

        // CHARACTERIZATION (green at HEAD): the flat schema already declares the shared property.
        assertThat(output.path("properties").path("diagnostics").path("type").asText())
                .isEqualTo("array");
        assertThat(output.path("properties").path("diagnostics").path("items").path("type").asText())
                .isEqualTo("string");

        // FR-020b — the real constraint: it must not be REQUIRED, or the schema misdescribes the only
        // bytes a healthy classpath can produce.
        assertThat(output.has("required"))
                .as("a top-level `required` would make `diagnostics` mandatory on a response Rule 1 "
                        + "strips it out of")
                .isFalse();

        // THE RED LEG: the schema's own enumeration of the docs-mode shape must name diagnostics.
        assertThat(output.path("description").asText())
                .as("this is the schema's only per-mode statement, and it is what a consumer reads to "
                        + "learn that docs mode can now carry diagnostics")
                .contains("docs (`pluginId`/`sectionId`/`found`/`content`/`diagnostics`)");
        assertThat(output.path("properties").path("diagnostics").path("description").asText())
                .contains("ALL THREE modes");
    }
}
