package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 — the position reader: which stored artifact fields become references, which channel
 * each belongs to, and what the whole-project externality decision does to the answer.
 *
 * <p>Built over REAL extraction output rather than hand-made artifacts, so the fields it reads are
 * the ones the extractor actually writes. A hand-built fixture would happily pass while the
 * production field name was misspelled.
 */
class ExternalTypeReferencesTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> artifacts() {
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private List<ExternalTypeReferences.Reference> minted() {
        return ExternalTypeReferences.from(artifacts()).references().stream()
                .filter(ExternalTypeReferences.Reference::mints)
                .toList();
    }

    private void writeSurfaceFixture() throws IOException {
        write("src/main/java/com/acme/Surface.java", """
                package com.acme;
                import org.vendor.Ext;
                import org.vendor.Held;
                import org.vendor.Made;
                import org.vendor.Boom;
                @Deprecated
                public class Surface implements Ext {
                    private Held held;
                    public Made make(Ext argument) throws Boom {
                        return null;
                    }
                }
                """);
    }

    // ---- the seven positions ----------------------------------------------------------------------

    @Test
    void everyStoredDeclaredTypePositionBecomesAReferenceInItsOwnChannel() throws IOException {
        writeSurfaceFixture();
        write("src/main/java/com/acme/Point.java", """
                package com.acme;
                import org.vendor.Coordinate;
                public record Point(Coordinate x) {}
                """);
        write("src/main/java/com/acme/Base.java", """
                package com.acme;
                import org.vendor.Root;
                public class Base extends Root {}
                """);

        assertThat(minted())
                .extracting(ExternalTypeReferences.Reference::position,
                        ExternalTypeReferences.Reference::channel,
                        ExternalTypeReferences.Reference::fullyQualifiedName)
                .contains(
                        tuple(ExternalTypeReferences.INTERFACES,
                                ExternalTypeReferences.CHANNEL_DECLARATION, "org.vendor.Ext"),
                        tuple(ExternalTypeReferences.SUPERCLASS,
                                ExternalTypeReferences.CHANNEL_DECLARATION, "org.vendor.Root"),
                        tuple(ExternalTypeReferences.FIELD_TYPE,
                                ExternalTypeReferences.CHANNEL_USAGE, "org.vendor.Held"),
                        tuple(ExternalTypeReferences.RETURN_TYPE,
                                ExternalTypeReferences.CHANNEL_USAGE, "org.vendor.Made"),
                        tuple(ExternalTypeReferences.PARAMETER_TYPES,
                                ExternalTypeReferences.CHANNEL_USAGE, "org.vendor.Ext"),
                        tuple(ExternalTypeReferences.THROWS_TYPES,
                                ExternalTypeReferences.CHANNEL_USAGE, "org.vendor.Boom"),
                        tuple(ExternalTypeReferences.COMPONENT_TYPE,
                                ExternalTypeReferences.CHANNEL_USAGE, "org.vendor.Coordinate"));
    }

    @Test
    void everyPositionInTheClosedSetIsReachedByTheFixtureSoTheClosureIsProvedNotAsserted()
            throws IOException {
        writeSurfaceFixture();
        write("src/main/java/com/acme/Point.java", """
                package com.acme;
                import org.vendor.Coordinate;
                public record Point(Coordinate x) {}
                """);
        write("src/main/java/com/acme/Base.java", """
                package com.acme;
                import org.vendor.Root;
                public class Base extends Root {}
                """);

        // Both directions: the fixture reaches every position in the closed set, and no position
        // outside it ever appears. One direction alone would let a silently-added eighth position
        // ship, or let a dropped seventh one pass unnoticed.
        assertThat(minted()).extracting(ExternalTypeReferences.Reference::position)
                .containsAll(ExternalTypeReferences.POSITIONS);
        assertThat(ExternalTypeReferences.POSITIONS).containsAll(
                minted().stream().map(ExternalTypeReferences.Reference::position).distinct().toList());
    }

    @Test
    void anAnnotationOnTheTypeIsNotAReference() throws IOException {
        writeSurfaceFixture();

        // `@Deprecated` is stored under `annotations`, which is deliberately NOT one of the seven
        // positions. If it were read, this fixture would yield a java.lang reference.
        assertThat(minted()).extracting(ExternalTypeReferences.Reference::written)
                .doesNotContain("Deprecated");
        assertThat(ExternalTypeReferences.POSITIONS).doesNotContain("annotations", "imports");
    }

    @Test
    void aLocalVariableDeclaredTypeIsNotAReference() throws IOException {
        write("src/main/java/com/acme/Local.java", """
                package com.acme;
                import org.vendor.OnlyLocal;
                public class Local {
                    public void run() {
                        OnlyLocal value = null;
                    }
                }
                """);

        // The stated v1 narrowing: local declarations are stored on no artifact.
        assertThat(minted()).extracting(ExternalTypeReferences.Reference::fullyQualifiedName)
                .doesNotContain("org.vendor.OnlyLocal");
    }

    // ---- the declaring-type scope -----------------------------------------------------------------

    @Test
    void aMemberQualifiesThroughItsDeclaringTypesImportsNotItsOwn() throws IOException {
        writeSurfaceFixture();

        // A member artifact carries no imports at all; without resolving to the declaring type the
        // single-type-import arm cannot fire and every usage reference would be undecidable.
        assertThat(minted())
                .filteredOn(reference -> ExternalTypeReferences.CHANNEL_USAGE.equals(reference.channel()))
                .isNotEmpty()
                .allSatisfy(reference -> assertThat(reference.outcome())
                        .isEqualTo(JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT));
        assertThat(minted())
                .filteredOn(reference -> ExternalTypeReferences.CHANNEL_USAGE.equals(reference.channel()))
                .allSatisfy(reference -> assertThat(reference.declaringType().qualifiedName())
                        .isEqualTo("com.acme.Surface"));
    }

    @Test
    void everyReferenceCarriesTheRealFileAndAOneBasedLine() throws IOException {
        writeSurfaceFixture();

        assertThat(minted()).isNotEmpty().allSatisfy(reference -> {
            assertThat(reference.sourcePath()).isEqualTo("src/main/java/com/acme/Surface.java");
            assertThat(reference.line()).isGreaterThanOrEqualTo(1);
        });
    }

    // ---- the externality decision -----------------------------------------------------------------

    @Test
    void anInTreeSupertypeIsNotAReferenceAtAll() throws IOException {
        write("src/main/java/com/acme/Contract.java", """
                package com.acme;
                public interface Contract {}
                """);
        write("src/main/java/com/acme/Impl.java", """
                package com.acme;
                public class Impl implements Contract {}
                """);

        assertThat(minted()).isEmpty();
    }

    /**
     * The predicate is blind to project membership on purpose, and this is where that is pinned.
     *
     * <p>An earlier cut asked a whole-project lookup here, which made a record's existence depend on
     * a global ABSENCE — and the two paths then disagreed in both directions: adding a type
     * elsewhere left a stale record behind, removing one failed to produce the record a full rebuild
     * makes. What this class emits is now a function of one compilation unit, and the platform's
     * shadowing rule removes the in-tree names once, over the union.
     */
    @Test
    void aNameThisRepositoryDeclaresIsStillPROPOSEDHereAndRemovedByTheUnionRule() throws IOException {
        write("src/main/java/com/other/Away.java", """
                package com.other;
                public interface Away {}
                """);
        write("src/main/java/com/acme/Client.java", """
                package com.acme;
                import com.other.Away;
                public class Client implements Away {}
                """);
        List<Artifact> everything = artifacts();

        assertThat(minted()).extracting(ExternalTypeReferences.Reference::fullyQualifiedName)
                .describedAs("the reference qualifies; the question of whether it is in-tree is not "
                        + "asked here")
                .containsExactly("com.other.Away");
        assertThat(io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing
                .dropShadowedPlaceholders(ExternalBoundaryArtifactFactory.appendTo(everything, "g")))
                .describedAs("and the union rule removes it, so the GRAPH never carries it")
                .noneMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
    }

    @Test
    void aReservedPlatformSupertypeIsSeenAndLabelledRatherThanSilentlyDropped() throws IOException {
        write("src/main/java/com/acme/Boom.java", """
                package com.acme;
                public class Boom extends java.io.IOException {}
                """);

        assertThat(ExternalTypeReferences.from(artifacts()).references())
                .extracting(ExternalTypeReferences.Reference::outcome)
                .contains(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE);
        assertThat(minted()).isEmpty();
    }

    @Test
    void aTypeVariableInScopeIsNotAReferenceWhetherItComesFromTheTypeOrTheMethod() throws IOException {
        write("src/main/java/com/acme/Box.java", """
                package com.acme;
                import com.vendor.Entry;
                import com.vendor.Payload;
                public class Box<Entry> {
                    private Entry shadowed;
                    public <Payload> Payload cast(Payload value) { return value; }
                }
                """);

        // Both names are imported AND both are type variables at their position. Without the
        // type-variable arm each would mint a boundary record for an import the position never used.
        assertThat(minted()).extracting(ExternalTypeReferences.Reference::fullyQualifiedName)
                .doesNotContain("com.vendor.Entry", "com.vendor.Payload");
        assertThat(ExternalTypeReferences.from(artifacts()).references())
                .filteredOn(reference -> "Entry".equals(reference.written())
                        || "Payload".equals(reference.written()))
                .isNotEmpty()
                .allSatisfy(reference -> assertThat(reference.outcome())
                        .isEqualTo(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE));
    }

    @Test
    void aMethodsTypeVariableIsNotVisibleToItsSiblings() throws IOException {
        write("src/main/java/com/acme/Sibling.java", """
                package com.acme;
                import com.vendor.Payload;
                public class Sibling {
                    public <Payload> Payload shadowing(Payload value) { return value; }
                    public Payload notShadowed() { return null; }
                }
                """);

        // The scope is layered per member, not folded into the compilation unit: `notShadowed`'s
        // return type is the imported one and must still mint.
        assertThat(minted()).extracting(ExternalTypeReferences.Reference::fullyQualifiedName)
                .contains("com.vendor.Payload");
    }

}
