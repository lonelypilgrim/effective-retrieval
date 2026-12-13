package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.PluginTypeDomain;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 345 (final-review C3) — the pin that did not exist when the feature shipped.
 *
 * <p>Feature 345's whole coverage census is built on {@link PluginTypeDomain#resolve}: an extractor
 * whose type domain does not resolve can never enter the completeness denominator, can never trigger a
 * demotion, and — when it is the ONLY extractor that would have claimed the files in a tree — lets the
 * generation report {@code honestZero: true} and the message <i>"That is a valid, empty index rather
 * than a coverage failure."</i> about a tree full of files an active extractor declares it reads.
 *
 * <p>Two shipped default extractors declared their single glob as a bare {@code String} instead of a
 * one-element {@code List}, so {@code resolve} returned empty for them and both fell out of the census.
 * The headline {@code .java} case survived only ACCIDENTALLY, because two unrelated plugins happen to
 * declare {@code List.of("*.java")} independently; the {@code .properties} case did not survive and
 * produced a live false honest-zero on a two-file tree. Nothing in the tree pinned either fact — every
 * US1 fixture used synthetic doubles with well-formed descriptors, so no test ever exercised the shipped
 * descriptor shape.
 *
 * <p>This test closes that: it runs against the REAL ServiceLoader roster of the distribution and states
 * the invariant generically — <b>a declared {@code filePatterns} MUST resolve to a domain</b>. It names
 * no plugin id and no pattern, so it holds for every plugin added later, in whichever of the two shapes
 * the declaration is written.
 */
class PluginTypeDomainDeclarationContractTest {

    @Test
    void everyPluginThatDeclaresFilePatternsResolvesATypeDomain() {
        List<PluginDescriptor> descriptors = descriptors();
        assertThat(descriptors).as("the distribution ServiceLoader roster must not be empty").isNotEmpty();

        List<String> declaredButUnresolvable = descriptors.stream()
                .filter(PluginTypeDomainDeclarationContractTest::declaresFilePatterns)
                .filter(descriptor -> PluginTypeDomain.resolve(descriptor, null, descriptor.id()).isEmpty())
                .map(PluginDescriptor::id)
                .sorted()
                .toList();

        assertThat(declaredButUnresolvable)
                .as("These extractors DECLARE a filePatterns default that the resolver cannot read, so "
                        + "they are invisible to the feature-345 coverage census: they never enter the "
                        + "completeness denominator and can never demote a generation. Fix the value "
                        + "SHAPE the resolver accepts (core-side) or the declaration — never this "
                        + "assertion.")
                .isEmpty();
    }

    /**
     * The other direction, so the invariant cannot be satisfied by a resolver that says yes to
     * everything: a plugin that declares NO {@code filePatterns} key must stay undeterminable (FR-013),
     * which is what makes {@code domainUnknownExtractors} an honest list rather than a fabricated one.
     */
    @Test
    void noPluginResolvesATypeDomainItNeverDeclared() {
        List<String> undeclaredButResolvable = descriptors().stream()
                .filter(descriptor -> !declaresFilePatterns(descriptor))
                .filter(descriptor -> PluginTypeDomain.resolve(descriptor, null, descriptor.id()).isPresent())
                .map(PluginDescriptor::id)
                .sorted()
                .toList();

        assertThat(undeclaredButResolvable)
                .as("an undeclared type domain must stay undeterminable (FR-013)")
                .isEmpty();
    }

    /**
     * The census figure the spec's own default-extractor inventory rests on, measured against the
     * shipped roster rather than restated from a table. The spec inventory reads 16 domain-declaring of
     * 24; the resolver must agree with it, because the FR-009 decision that per-extractor emptiness
     * never demotes is argued from exactly that denominator.
     */
    @Test
    void theDomainDeclaringCountMatchesTheSpecInventory() {
        List<PluginDescriptor> descriptors = descriptors();

        long resolvable = descriptors.stream()
                .filter(descriptor -> PluginTypeDomain.resolve(descriptor, null, descriptor.id()).isPresent())
                .count();

        // Feature 350 (ROADMAP #187) added the jaxrs plugin: 24 -> 25 descriptors. The RESOLVABLE
        // count is unchanged at 16, and deliberately so — jaxrs reads `.java` files under the
        // profile's resolved source roots, exactly like java-source, spring-beans and
        // annotation-entrypoint, none of which declares a `filePatterns` config key either. A type
        // domain is a file-NAME glob set; inventing one for a plugin whose domain is "every Java
        // file the profile resolves" would declare a narrower ownership than the plugin actually has.
        assertThat(descriptors).hasSize(25);
        assertThat(resolvable)
                .as("spec.md's default-extractor inventory: 16 of the 25 default extractors declare a "
                        + "type domain, 9 declare none. If this changes, the FR-009 rationale that "
                        + "quotes the ratio must change with it.")
                .isEqualTo(16L);
    }

    private static List<PluginDescriptor> descriptors() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
    }

    private static boolean declaresFilePatterns(PluginDescriptor descriptor) {
        if (descriptor.configSchema() == null) {
            return false;
        }
        for (PluginConfigKey key : descriptor.configSchema()) {
            if (key == null || !"filePatterns".equals(key.key())) {
                continue;
            }
            Object declared = key.defaultValue();
            if (declared instanceof CharSequence scalar) {
                return !scalar.toString().isBlank();
            }
            if (declared instanceof List<?> list) {
                return list.stream().anyMatch(item -> item != null && !item.toString().isBlank());
            }
            return false;
        }
        return false;
    }
}
