package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.TreeSet;

/**
 * Feature 412 (ROADMAP #332): the {@code followupQuery} an impact page advertises, as {@code er}'s own
 * {@code impact} subcommand (FR-002), without the binary name, as {@code search} names its own.
 *
 * <p>It carries every control the impact path reads that differs from
 * {@link RetrievalControls#defaults()} (FR-003), so running it pages the same ordered list. The cursor
 * is a bare offset, so a follow-up that dropped page one's {@code --max-depth} would page a different
 * list with no warning. An omitted control re-reads the record default on either surface, and feature
 * 401's guard keeps both surfaces' no-flag values equal to it.
 *
 * <p>{@code intermediateKinds} and {@code minScore} are never carried: the CLI parses both and the
 * impact path reads neither, so carrying them would claim an effect they do not have.
 */
final class ImpactFollowupCommand {

    private ImpactFollowupCommand() {
    }

    static String render(String originId, RetrievalControls controls, String cursor) {
        return withControls(new StringBuilder("impact ").append(quote(originId)), controls, cursor);
    }

    /** Feature 531 (D7): the {@code --ids} mode, the distinct requested ids ascending. */
    static String renderIds(List<String> ids, RetrievalControls controls, String cursor) {
        return withControls(new StringBuilder("impact --ids ").append(quote(String.join(",", ids))), controls,
                cursor);
    }

    /**
     * Feature 531 (D7): the {@code --from-diff} mode. {@code --base} and {@code --head} are written only when the
     * request gave them, so a working-tree request never gets a fake ref.
     */
    static String renderDiff(DiffSeedRequest request, RetrievalControls controls, String cursor) {
        StringBuilder out = new StringBuilder("impact --from-diff");
        if (request.baseRef() != null) {
            out.append(" --base ").append(quote(request.baseRef()));
        }
        if (request.headRef() != null) {
            out.append(" --head ").append(quote(request.headRef()));
        }
        if (request.diffPaths() != null) {
            for (String path : request.diffPaths()) {
                out.append(" --diff-path ").append(quote(path));
            }
        }
        return withControls(out, controls, cursor);
    }

    private static String withControls(StringBuilder out, RetrievalControls controls, String cursor) {
        RetrievalControls defaults = RetrievalControls.defaults();
        if (controls.maxDepth() != defaults.maxDepth()) {
            out.append(" --max-depth ").append(controls.maxDepth());
        }
        if (controls.maxResults() != defaults.maxResults()) {
            out.append(" --max-results ").append(controls.maxResults());
        }
        if (controls.maxResponseSize() != defaults.maxResponseSize()) {
            out.append(" --max-response-size ").append(controls.maxResponseSize());
        }
        if (!controls.allowedLinkTypes().isEmpty()) {
            out.append(" --link-types ").append(quote(String.join(",", new TreeSet<>(controls.allowedLinkTypes()))));
        }
        if (controls.includeLexical()) {
            out.append(" --include-lexical");
        }
        if (controls.includeMentions()) {
            out.append(" --include-mentions");
        }
        if (controls.includeMay()) {
            out.append(" --include-may");
        }
        if (controls.includeImportOnly()) {
            out.append(" --include-import-only");
        }
        // The cursor is Base64 ([A-Za-z0-9+/=]); no POSIX shell treats those characters specially.
        return out.append(" --cursor ").append(cursor).toString();
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
