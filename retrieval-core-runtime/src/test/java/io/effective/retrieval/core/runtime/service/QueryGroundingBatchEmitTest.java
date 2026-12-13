package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.index.lucene.IndexVocabularyEnumerator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 369 (T017, research D-9) — the ONE test-scope Java entrypoint the Python driver invokes,
 * and the only producer of the C-B channel.
 *
 * <pre>
 * ./mvnw -q test -pl retrieval-core-runtime -am \
 *        -Dtest='QueryGroundingDifferentialOracleTest,QueryGroundingBatchEmitTest' \
 *        -DforkCount=1 -DreuseForks=true \
 *        -Dq369.queries=&lt;in.json&gt; -Dq369.index=&lt;served index&gt; -Dq369.out=&lt;cb-channel.jsonl&gt;
 * </pre>
 *
 * <p><strong>It opens the served index itself</strong> ({@link QueryGroundingBatch#vocabulary()}),
 * rather than relying on the oracle having run first — Surefire does not order classes, and a gate
 * that depends on class order is not a gate. One reused fork plus {@code openOnce}'s memo is what
 * makes it one vocabulary object; the emit is complete whether or not the oracle class is selected.
 *
 * <p><strong>A JUnit test rather than a {@code main()}</strong>: under Surefire the classpath, the
 * JVM args and the module placement are the ones {@code clean verify} proves, so the batch cannot
 * succeed against a configuration the build does not sanction. It is an <em>emitter</em>, not a
 * check, and {@code @EnabledIfSystemProperty} keeps it from ever contributing a green to an ordinary
 * verify run.
 *
 * <p><strong>A non-zero exit leaves no usable output.</strong> The file is written once, at the end,
 * after every line is built — so an oracle failure in the same invocation can never leave a partial
 * channel behind, and the driver discards the file on a non-zero exit regardless.
 */
@EnabledIfSystemProperty(named = "q369.queries", matches = ".+")
class QueryGroundingBatchEmitTest {

    @Test
    void emitOneCbChannelLinePerProbeId() throws IOException {
        IndexVocabularyEnumerator enumerator = QueryGroundingBatch.vocabulary();
        List<Artifact> vocabulary = enumerator.artifacts();
        QueryGroundingEvaluator evaluator = new QueryGroundingEvaluator(vocabulary);
        List<QueryGroundingBatch.Entry> entries = QueryGroundingBatch.entries();
        Path out = QueryGroundingBatch.requiredPath("q369.out");

        ObjectMapper mapper = new ObjectMapper();
        StringBuilder lines = new StringBuilder();
        for (QueryGroundingBatch.Entry entry : entries) {
            List<String> tokens = evaluator.distinctiveTokens(entry.query());
            Map<String, QueryGroundingEvaluator.Resolution> resolutions =
                    evaluator.resolveAll(tokens);

            ObjectNode line = mapper.createObjectNode();
            line.put("probeId", entry.probeId());
            line.put("generationId", enumerator.generationId());
            ArrayNode tokenArray = line.putArray("distinctiveTokens");
            tokens.forEach(tokenArray::add);
            ObjectNode resolutionNode = line.putObject("resolutions");
            for (Map.Entry<String, QueryGroundingEvaluator.Resolution> resolved
                    : resolutions.entrySet()) {
                ObjectNode verdict = resolutionNode.putObject(resolved.getKey());
                verdict.put("resolved", resolved.getValue().resolved());
                verdict.put("artifactId", resolved.getValue().artifactId());
                verdict.put("branch", resolved.getValue().branch());
            }
            line.put("cbFired", evaluator.cbFired(tokens, resolutions));
            line.put("cbFiredUniversal", evaluator.cbFiredUniversal(tokens, resolutions));
            ArrayNode generic = line.putArray("genericTokens");
            evaluator.genericTokens().forEach(generic::add);
            ObjectNode version = line.putObject("predicateVersion");
            // FR-014: DERIVED from the production source, never transcribed — see
            // QueryGroundingBatch#predicateVersion. Transcribed literals went stale on this
            // feature's OWN ship (11 lines added earlier in RetrievalService.java), which would have
            // made a fresh emit at this HEAD refuse itself for `predicate-version-drift`.
            QueryGroundingBatch.predicateVersion().forEach(version::put);
            line.put("jvmDefaultLocale", QueryGroundingEvaluator.jvmDefaultLocale());
            lines.append(mapper.writeValueAsString(line)).append('\n');
        }

        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, lines.toString());

        assertThat(entries).isNotEmpty();
        assertThat(Files.readAllLines(out))
                .as("one line per probeId at generation %s", enumerator.generationId())
                .hasSize(entries.size());
    }
}
