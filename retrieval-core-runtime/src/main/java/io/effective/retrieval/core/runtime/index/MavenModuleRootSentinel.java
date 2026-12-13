package io.effective.retrieval.core.runtime.index;

/**
 * Feature 349 (FR-010a, research D6) — the module-path value for a Maven ROOT project.
 *
 * <p>{@code "root"} is not invented here: {@code MavenModuleFields.ROOT_SENTINEL} and
 * {@code MavenReactorReader} in the Maven plugin already use exactly this token for the root pom, so
 * the detector and the plugin share one vocabulary. The empty string was rejected because
 * {@code ProjectRootInventory}'s {@code sortedDistinct} filters blank strings out, which would
 * silently drop the root module from the inventory.
 */
final class MavenModuleRootSentinel {

    static final String ROOT = "root";

    private MavenModuleRootSentinel() {
    }
}
