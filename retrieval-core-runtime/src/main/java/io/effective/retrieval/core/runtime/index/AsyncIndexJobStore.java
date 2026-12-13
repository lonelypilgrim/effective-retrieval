package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

public class AsyncIndexJobStore {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final Pattern JOB_ID = Pattern.compile("^index-job-[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-"
            + "[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    public static Path statePath(Path projectRoot) {
        return IndexingCoordinator.workspacePath(projectRoot.toAbsolutePath().normalize())
                .resolve("async-index-job.json");
    }

    public void save(Path projectRoot, AsyncIndexJobState state) {
        validate(state);
        Path file = statePath(projectRoot);
        try {
            Files.createDirectories(file.getParent());
            Path tempFile = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
            try {
                MAPPER.writeValue(tempFile.toFile(), toJsonMap(state));
                try (FileChannel channel = FileChannel.open(tempFile, StandardOpenOption.READ)) {
                    channel.force(true);
                }
                moveAtomically(tempFile, file);
            } catch (IOException | RuntimeException | Error failure) {
                // Feature 437: remove only this attempt's own temp file; never the destination or siblings.
                deleteOwnedTemp(tempFile, failure);
                throw failure;
            }
        } catch (IOException ex) {
            throw new IndexingException("Unable to save async index job state " + file, ex);
        }
    }

    /** Best-effort: a refused deletion is attached to {@code primary}, which always stays the thrown error. */
    static void deleteOwnedTemp(Path tempFile, Throwable primary) {
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException | RuntimeException cleanupFailure) {
            primary.addSuppressed(cleanupFailure);
        }
    }

    public Optional<AsyncIndexJobState> load(Path projectRoot) {
        Path file = statePath(projectRoot);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            List<Diagnostic> diagnostics = new ArrayList<>();
            for (JsonNode node : root.path("diagnostics")) {
                diagnostics.add(MAPPER.convertValue(node, Diagnostic.class));
            }
            IndexingValidationSummary validationSummary = root.path("validationSummary").isNull()
                    || root.path("validationSummary").isMissingNode()
                    ? null
                    : MAPPER.convertValue(root.path("validationSummary"), IndexingValidationSummary.class);
            return Optional.of(new AsyncIndexJobState(
                    text(root, "jobId"),
                    text(root, "projectRoot"),
                    AsyncIndexState.valueOf(text(root, "state")),
                    instant(root, "requestedAt"),
                    instant(root, "startedAt"),
                    instant(root, "completedAt"),
                    text(root, "artifactGenerationId"),
                    text(root, "graphGenerationId"),
                    root.path("queuePosition").isNull() || root.path("queuePosition").isMissingNode()
                            ? null : root.path("queuePosition").intValue(),
                    root.path("timeInStateSeconds").longValue(),
                    diagnostics,
                    validationSummary, text(root, "startingPublicationEpoch")));
        } catch (IOException | IllegalArgumentException ex) {
            throw new IndexingException("Unable to load async index job state " + file, ex);
        }
    }

    private void validate(AsyncIndexJobState state) {
        if (state == null) {
            throw new IllegalArgumentException("state is required");
        }
        if (state.jobId() != null && !JOB_ID.matcher(state.jobId()).matches()) {
            throw new IllegalArgumentException("jobId must use index-job-<uuid> format");
        }
        if ((state.state() == AsyncIndexState.SUCCEEDED || state.state() == AsyncIndexState.REUSED)
                && (state.completedAt() == null
                || blank(state.artifactGenerationId())
                || blank(state.graphGenerationId()))) {
            throw new IllegalArgumentException("SUCCEEDED and REUSED require completedAt, artifactGenerationId, "
                    + "and graphGenerationId");
        }
    }

    private Map<String, Object> toJsonMap(AsyncIndexJobState state) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobId", state.jobId());
        payload.put("projectRoot", state.projectRoot());
        payload.put("state", state.state().name());
        payload.put("requestedAt", string(state.requestedAt()));
        payload.put("startedAt", string(state.startedAt()));
        payload.put("completedAt", string(state.completedAt()));
        payload.put("artifactGenerationId", state.artifactGenerationId());
        payload.put("graphGenerationId", state.graphGenerationId());
        payload.put("queuePosition", state.queuePosition());
        payload.put("timeInStateSeconds", state.timeInStateSeconds());
        payload.put("diagnostics", state.diagnostics());
        payload.put("validationSummary", state.validationSummary());
        if (state.startingPublicationEpoch() != null) {
            payload.put("startingPublicationEpoch", state.startingPublicationEpoch());
        }
        return payload;
    }

    private void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String string(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static Instant instant(JsonNode root, String field) {
        String text = text(root, field);
        return text == null ? null : Instant.parse(text);
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
