package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): an optional caller-supplied code or design fragment (research D9). RC1 CARRIES
 * and echoes fragments for the packet's {@code mapsTo} linkage but performs NO reasoning over their
 * bodies — intra-fragment reasoning is the RC3 executor's job.
 *
 * @param fragmentId caller-assigned identifier
 * @param type       {@code source} | {@code designDoc}
 * @param mapsTo     artifact ID this fragment maps to (optional, may be empty)
 * @param path       source path (optional, may be empty)
 * @param lines      line range e.g. {@code "120-180"} (optional, may be empty)
 * @param language   optional language hint (may be empty)
 * @param text       the supplied body
 */
public record ReviewFragment(
        String fragmentId,
        String type,
        String mapsTo,
        String path,
        String lines,
        String language,
        String text) {
    public ReviewFragment {
        fragmentId = fragmentId == null ? "" : fragmentId.trim();
        type = type == null ? "" : type.trim();
        mapsTo = mapsTo == null ? "" : mapsTo.trim();
        path = path == null ? "" : path.trim();
        lines = lines == null ? "" : lines.trim();
        language = language == null ? "" : language.trim();
        text = text == null ? "" : text;
    }
}
