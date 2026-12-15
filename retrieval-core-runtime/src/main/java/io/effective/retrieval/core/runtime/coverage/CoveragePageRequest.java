package io.effective.retrieval.core.runtime.coverage;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;

/** A missing cursor starts a walk. A supplied cursor must be canonical, even on page one. */
public record CoveragePageRequest(String cursor, ToIntFunction<TestCoverageView> payloadBytes,
                                  Path requestedRoot) {
    public CoveragePageRequest(String cursor, ToIntFunction<TestCoverageView> payloadBytes) {
        this(cursor, payloadBytes, null);
    }

    /** Retain the caller's scope even when an embedded facade has only one injected service. */
    public CoveragePageRequest atRoot(Path root) {
        return new CoveragePageRequest(cursor, payloadBytes, root.toAbsolutePath().normalize());
    }

    private static final Pattern TOKEN = Pattern.compile("cv1[.][1-9][0-9]{0,9}[.][0-9a-f]{64}");

    public CoveragePageRequest {
        Objects.requireNonNull(payloadBytes);
    }

    boolean invalid() {
        if (cursor == null) return false;
        return cursor.length() > 128 || !TOKEN.matcher(cursor).matches()
                || Long.parseLong(cursor, 4, cursor.indexOf('.', 4), 10) > Integer.MAX_VALUE;
    }

    int offset() {
        return cursor == null ? 0 : Integer.parseInt(cursor, 4, cursor.indexOf('.', 4), 10);
    }
}
