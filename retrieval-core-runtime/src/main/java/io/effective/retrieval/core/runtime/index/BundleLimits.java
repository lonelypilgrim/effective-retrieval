package io.effective.retrieval.core.runtime.index;

/** Inclusive limits for the v1 archive and nested graph decoding. */
record BundleLimits(long rawBytes, int entries, long centralBytes, int nameBytes, long memberBytes,
                    long totalBytes, long bundleManifestBytes, long indexManifestBytes, long graphBytes) {
    private static final long MIB = 1L << 20;
    private static final long GIB = 1L << 30;

    static final BundleLimits DEFAULT = new BundleLimits(20 * GIB, 16_384, 8 * MIB, 1_024,
            4 * GIB, 16 * GIB, 4 * MIB, 64 * MIB, 8 * GIB);
}
