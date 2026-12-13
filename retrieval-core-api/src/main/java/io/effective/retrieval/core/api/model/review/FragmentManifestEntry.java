package io.effective.retrieval.core.api.model.review;

/**
 * Feature 232 (RC3.2): a slim descriptor of one reviewed source fragment — everything the caller needs to
 * know WHAT the model saw and HOW to re-fetch it, WITHOUT the body bytes. Replaces the body-carrying
 * {@link ReviewFragment} in the returned advisory response (the executor still receives full bodies via its
 * separate argument). {@code byteCount} is the UTF-8 byte length of the body that WAS sent to the model.
 *
 * @param fragmentId the fragment's identifier (copied from the {@link ReviewFragment})
 * @param mapsTo     the artifact ID this fragment maps to (evidence pointer)
 * @param path       project-root-relative source path (may be empty)
 * @param lines      1-based line range e.g. {@code "120-180"} (may be empty)
 * @param language   coarse language hint (may be empty)
 * @param byteCount  UTF-8 byte length of the fragment body (NOT the body itself)
 */
public record FragmentManifestEntry(
        String fragmentId,
        String mapsTo,
        String path,
        String lines,
        String language,
        int byteCount) {
}
