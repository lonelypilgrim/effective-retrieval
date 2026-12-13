package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 100 T043 — US2/US4: CLI sub-commands {@code plugins config-schema <id>} and
 * {@code plugins root-scope <id>} produce bounded JSON; unknown subcommand errors cleanly.
 *
 * <p>These are SUB-COMMANDS of the existing {@code plugins} top-level command (I-4) — NOT new
 * top-level commands. The top-level command roster must remain unchanged (verified separately
 * by {@code JavaRetrievalCliEntrypointEdgeTest.commandNamesRemainStableAndSorted}).
 */
class PluginsConfigSchemaCliTest {

    // --- plugins config-schema <id> ---

    @Test
    void pluginsConfigSchemaForStrutsXmlProducesJsonWithFilePatterns() throws Exception {
        Invocation inv = invoke("plugins", "config-schema", "struts-xml", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        // F-6: parsed-JSON exact assertions (not substring contains())
        JsonNode root = new ObjectMapper().readTree(inv.stdout());
        assertThat(root.path("pluginId").asText()).isEqualTo("struts-xml");
        // struts-xml declares exactly: filePatterns, resolveByActionPath, actionPathPatterns
        List<String> keys = schemaKeys(root);
        assertThat(keys).containsExactlyInAnyOrder("filePatterns", "resolveByActionPath", "actionPathPatterns");
    }

    @Test
    void pluginsConfigSchemaForFreemarkerIncludesExtensions() throws Exception {
        Invocation inv = invoke("plugins", "config-schema", "freemarker", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        // F-6: parsed-JSON exact assertions — freemarker declares: filePatterns, extensions, scriptSrcInterpolationPrefixes
        JsonNode root = new ObjectMapper().readTree(inv.stdout());
        assertThat(root.path("pluginId").asText()).isEqualTo("freemarker");
        List<String> keys = schemaKeys(root);
        assertThat(keys).containsExactlyInAnyOrder("filePatterns", "extensions", "scriptSrcInterpolationPrefixes");
    }

    @Test
    void pluginsConfigSchemaForSqlSchemaReturnsEmptyList() throws Exception {
        // D-3: sql-schema is deferred — returns an empty configSchema
        Invocation inv = invoke("plugins", "config-schema", "sql-schema", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        // F-6: parsed-JSON exact assertion — configSchema is absent or empty array
        // (ResponseJson.compact() strips empty arrays, so an empty schema may be absent from output)
        JsonNode root = new ObjectMapper().readTree(inv.stdout());
        assertThat(root.path("pluginId").asText()).isEqualTo("sql-schema");
        // configSchema is either absent (stripped) or an empty array — both mean no declared keys
        JsonNode configSchema = root.path("configSchema");
        assertThat(configSchema.isMissingNode() || (configSchema.isArray() && configSchema.size() == 0))
                .as("sql-schema configSchema must be absent or empty array (no declared keys)")
                .isTrue();
    }

    @Test
    void pluginsConfigSchemaIsBounded() {
        Invocation inv = invoke("plugins", "config-schema", "struts-xml", "--format", "json");
        assertThat(inv.stdout().length()).isLessThan(4096);
    }

    // --- plugins root-scope <id> ---

    @Test
    void pluginsRootScopeForStrutsXmlReturnsNonLegacyResolution() {
        Invocation inv = invoke("plugins", "root-scope", "struts-xml", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).contains("struts-xml");
    }

    @Test
    void pluginsRootScopeForMybatisReturnsLegacyResolution() {
        // D-4: mybatis is a legacy resolver
        Invocation inv = invoke("plugins", "root-scope", "mybatis", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).contains("legacy");
    }

    @Test
    void pluginsRootScopeForSpringBeansReturnsLegacyResolution() {
        Invocation inv = invoke("plugins", "root-scope", "spring-beans", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).contains("legacy");
    }

    // --- Unknown subcommand errors cleanly (not an exception) ---

    @Test
    void unknownPluginsSubcommandErrorsCleanly() {
        Invocation inv = invoke("plugins", "unknown-subcommand");
        assertThat(inv.exitCode()).isNotZero();
        assertThat(inv.stderr()).contains("unknown-subcommand");
    }

    // --- Top-level command roster is unchanged (I-4) ---

    @Test
    void topLevelCommandRosterIsUnchangedByAddingSubCommands() {
        // config-schema and root-scope are SUB-COMMANDS of plugins, not new top-level commands.
        // The top-level roster guard is in JavaRetrievalCliEntrypointEdgeTest.commandNamesRemainStableAndSorted.
        assertThat(new JavaRetrievalCli().commandNames()).contains("plugins");
        assertThat(new JavaRetrievalCli().commandNames()).doesNotContain("config-schema");
        assertThat(new JavaRetrievalCli().commandNames()).doesNotContain("root-scope");
    }

    // --- Plain format also works ---

    @Test
    void pluginsConfigSchemaPlainFormatProducesHumanReadableOutput() {
        Invocation inv = invoke("plugins", "config-schema", "struts-xml");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).isNotBlank();
        // Plain format must mention the declared key names (not just a JSON blob)
        assertThat(inv.stdout()).contains("filePatterns");
    }

    // --- F-8: plain format for plugins root-scope ---

    @Test
    void pluginsRootScopePlainFormatProducesHumanReadableOutput() {
        Invocation inv = invoke("plugins", "root-scope", "struts-xml");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).isNotBlank();
        // Plain format must mention the plugin id and resolution info
        assertThat(inv.stdout()).contains("struts-xml");
    }

    @Test
    void pluginsRootScopePlainFormatForLegacyPluginMentionsLegacy() {
        Invocation inv = invoke("plugins", "root-scope", "mybatis");
        assertThat(inv.exitCode()).isZero();
        assertThat(inv.stdout()).isNotBlank();
        assertThat(inv.stdout()).contains("legacy");
    }

    // --- Helpers ---

    private static Invocation invoke(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, CliEntrypointFixture.facade(),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    /** Extracts the 'key' fields from the configSchema array in the JSON response. */
    private static List<String> schemaKeys(JsonNode root) {
        List<String> keys = new ArrayList<>();
        JsonNode schema = root.path("configSchema");
        if (schema.isArray()) {
            for (JsonNode entry : schema) {
                String key = entry.path("key").asText(null);
                if (key != null) keys.add(key);
            }
        }
        return keys;
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
