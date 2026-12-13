package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.plugin.skip.SkipCategory;

import java.util.Comparator;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 533 (D7, data model): one file a plugin skipped, and why. Identity is ({@code pluginId}, {@code path},
 * {@code code}); the first emission's details are kept.
 *
 * @param pluginId the plugin whose context emitted the skip
 * @param path project-relative, {@code /}-separated
 * @param code the diagnostic code
 * @param category the D5 category
 * @param details the first emission's details, as emitted
 */
public record SkipReceipt(String pluginId, String path, String code, SkipCategory category,
                          Map<String, Object> details) {

    /** Sidecar and listing order: path, then plugin, then code. */
    public static final Comparator<SkipReceipt> ORDER = Comparator.comparing(SkipReceipt::path)
            .thenComparing(SkipReceipt::pluginId).thenComparing(SkipReceipt::code);

    public SkipReceipt {
        Objects.requireNonNull(pluginId, "pluginId");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(category, "category");
        details = details == null ? Map.of() : details;
    }

    /** The identity a duplicate emission merges on. */
    public Key key() {
        return new Key(pluginId, path, code);
    }

    /** Receipt identity (D7). */
    public record Key(String pluginId, String path, String code) {
    }
}
