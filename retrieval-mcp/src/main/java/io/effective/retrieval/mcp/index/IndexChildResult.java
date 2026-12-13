package io.effective.retrieval.mcp.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Feature 532 (plan D6): the result file {@code er.index-child-result/1} a child writes once
 * {@code indexProjectOwned} returns or throws.
 */
public record IndexChildResult(
        String jobId,
        Outcome outcome,
        String artifactGenerationId,
        String graphGenerationId,
        List<Diagnostic> diagnostics,
        IndexingValidationSummary validationSummary,
        boolean refreshSucceeded
) {
    public static final String SCHEMA = "er.index-child-result/1";
    /**
     * Configured exactly as {@code AsyncIndexJobStore}'s mapper, and used the same way (a map written, records read
     * back through {@code convertValue}), so a result persists exactly what an in-process job record persists. The
     * round-trip equality is pinned by {@code IndexChildResultTest}.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public enum Outcome { COMPLETED, ATTEMPT_FAILED }

    public IndexChildResult {
        java.util.Objects.requireNonNull(jobId, "jobId");
        java.util.Objects.requireNonNull(outcome, "outcome");
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /** Writes through a temp file and an atomic move, so a reader never sees a partial file. */
    public void write(Path file) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("schema", SCHEMA);
        payload.put("jobId", jobId);
        payload.put("outcome", outcome.name());
        payload.put("artifactGenerationId", artifactGenerationId);
        payload.put("graphGenerationId", graphGenerationId);
        payload.put("diagnostics", diagnostics);
        payload.put("validationSummary", validationSummary);
        payload.put("refreshSucceeded", refreshSucceeded);
        Path temp = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            try {
                MAPPER.writeValue(temp.toFile(), payload);
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.READ)) {
                    channel.force(true);
                }
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to write the index child result " + file, ex);
        }
    }

    /** Reads {@code file}; a wrong schema or job id, or any parse failure, is {@link Read.State#UNREADABLE}. */
    public static Read read(Path file, String expectedJobId) {
        if (!Files.exists(file)) {
            return Read.absent();
        }
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            if (root == null || !root.isObject() || !SCHEMA.equals(text(root, "schema"))
                    || !java.util.Objects.equals(expectedJobId, text(root, "jobId"))
                    || !root.path("refreshSucceeded").isBoolean()) {
                return Read.unreadable();
            }
            Outcome outcome = Outcome.valueOf(java.util.Objects.requireNonNull(text(root, "outcome")));
            List<Diagnostic> diagnostics = new ArrayList<>();
            for (JsonNode node : root.path("diagnostics")) {
                diagnostics.add(MAPPER.convertValue(node, Diagnostic.class));
            }
            JsonNode summary = root.path("validationSummary");
            return Read.readable(new IndexChildResult(expectedJobId, outcome, text(root, "artifactGenerationId"),
                    text(root, "graphGenerationId"), diagnostics,
                    summary.isMissingNode() || summary.isNull() ? null
                            : MAPPER.convertValue(summary, IndexingValidationSummary.class),
                    root.path("refreshSucceeded").booleanValue()));
        } catch (IOException | RuntimeException ex) {
            return Read.unreadable();
        }
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    /** What a result file held. {@code result} is non-null exactly when {@code state} is READABLE. */
    public record Read(State state, IndexChildResult result) {
        public enum State { ABSENT, UNREADABLE, READABLE }

        public static Read absent() {
            return new Read(State.ABSENT, null);
        }

        public static Read unreadable() {
            return new Read(State.UNREADABLE, null);
        }

        public static Read readable(IndexChildResult result) {
            return new Read(State.READABLE, java.util.Objects.requireNonNull(result, "result"));
        }

        public Read {
            java.util.Objects.requireNonNull(state, "state");
            if ((state == State.READABLE) != (result != null)) {
                throw new IllegalArgumentException("result must be present exactly when READABLE");
            }
        }
    }
}
