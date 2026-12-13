package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * Aggregates discovered {@link StructureProvider}s into a per-kind lookup
 * (Feature 058). Same-kind providers are ordered ascending by
 * {@link StructureProvider#pluginId()} so section order is deterministic and
 * test-pinnable (research R4); {@code ServiceLoader} order alone is
 * classloader-dependent. Core declares no providers (constitution §I); plugins
 * register via {@code META-INF/services}.
 */
public final class StructureProviderRegistry {

    private final Map<String, List<StructureProvider>> byKind;

    public StructureProviderRegistry(List<StructureProvider> providers) {
        Map<String, List<StructureProvider>> grouped = new LinkedHashMap<>();
        for (StructureProvider provider : providers == null ? List.<StructureProvider>of() : providers) {
            for (String kind : provider.supportedKinds()) {
                grouped.computeIfAbsent(kind, key -> new ArrayList<>()).add(provider);
            }
        }
        for (List<StructureProvider> list : grouped.values()) {
            list.sort(Comparator.comparing(StructureProvider::pluginId));
        }
        this.byKind = grouped;
    }

    /** Build a registry from {@code ServiceLoader}-discovered providers. */
    public static StructureProviderRegistry fromServiceLoader() {
        List<StructureProvider> providers = ServiceLoader.load(StructureProvider.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new StructureProviderRegistry(providers);
    }

    /** Providers for {@code kind} in deterministic {@code pluginId} order; empty if none. */
    public List<StructureProvider> providersFor(String kind) {
        if (kind == null) {
            return List.of();
        }
        return byKind.getOrDefault(kind, List.of());
    }
}
