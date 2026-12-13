package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 178 (T016): the forked-JVM entry point for the determinism test. Builds the
 * {@link EdgeTypeRegistry} from the ServiceLoader plugin set and prints a deterministic serialized form
 * of {@code all()} to stdout. The 173 lesson: {@code Map.copyOf} reseeds per JVM, so a record-equality
 * assertion would miss ordering drift — the test forks a NEW process (different hash seed) and compares
 * this serialized output byte-for-byte.
 */
public final class EdgeTypeRegistryDeterminismMain {

    private EdgeTypeRegistryDeterminismMain() {
    }

    /** A stable, line-oriented serialization of the registry: one entry per line, fields '|'-joined. */
    static String serialize(EdgeTypeRegistry registry) {
        StringBuilder sb = new StringBuilder();
        for (EdgeTypeDescriptor d : registry.all()) {
            sb.append(d.name())
                    .append('|').append(String.join(",", d.owningPlugins()))
                    .append('|').append(d.description())
                    .append('|').append(d.confidenceClass())
                    .append('|').append(d.version())
                    .append('\n');
        }
        return sb.toString();
    }

    static EdgeTypeRegistry buildFromServiceLoader() {
        List<PluginDescriptor> descriptors = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
        return EdgeTypeRegistry.build(descriptors, new SchemaRegistry());
    }

    public static void main(String[] args) {
        System.out.print(serialize(buildFromServiceLoader()));
    }
}
