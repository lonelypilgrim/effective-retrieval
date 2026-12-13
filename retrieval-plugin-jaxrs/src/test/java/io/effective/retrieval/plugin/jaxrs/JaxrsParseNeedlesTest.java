package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.javaparse.SourceNeedles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (FR-022) — the byte-scan needle set.
 *
 * <p><b>This class exists because the FR-022 guard was VACUOUS until it did.</b> Sabotaging the
 * needle set to the {@code @Name} spelling produced ZERO failures across the whole suite: every
 * fixture in the feature writes {@code @Path} and {@code @GET} literally, and the unit test that
 * does cover fully-qualified usage parses a string directly, bypassing the gate entirely. The needle
 * gate is a silent-loss surface — a file it rejects is never parsed and never diagnosed — so the one
 * property that matters is that it does not reject a real resource.
 */
class JaxrsParseNeedlesTest {

    @TempDir
    Path dir;

    private Path write(String name, String source) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, source);
        return file;
    }

    @Test
    @DisplayName("FR-022 — a FULLY-QUALIFIED annotation usage passes the gate")
    void aFullyQualifiedAnnotationUsagePassesTheGate() throws IOException {
        // This file contains no "@Path" or "@GET" substring anywhere. A needle set spelled with the
        // at-sign would reject it, the file would never be parsed, and its routes would vanish with
        // no diagnostic — which is exactly the shape feature 347 recorded as FR-025a.
        Path file = write("Qualified.java", """
                package acme;
                @jakarta.ws.rs.Path("/accounts")
                class AccountResource {
                    @jakarta.ws.rs.GET
                    String list() { return null; }
                }
                """);

        assertThat(file).content().doesNotContain("@Path").doesNotContain("@GET");
        assertThat(SourceNeedles.containsAny(file, 0,
                JaxrsEndpointArtifactExtractor.PARSE_NEEDLES)).isTrue();
    }

    @Test
    @DisplayName("FR-022 — the legal `@ Path` whitespace form passes the gate")
    void theLegalWhitespaceFormPassesTheGate() throws IOException {
        // `@ Path` is legal Java. It contains no "@Path" substring either.
        Path file = write("Spaced.java", """
                package acme;
                @ Path("/accounts")
                class AccountResource {
                    @ GET
                    String list() { return null; }
                }
                """);

        assertThat(file).content().doesNotContain("@Path");
        assertThat(SourceNeedles.containsAny(file, 0,
                JaxrsEndpointArtifactExtractor.PARSE_NEEDLES)).isTrue();
    }

    @Test
    @DisplayName("FR-022 — an ordinary simple-name usage passes the gate")
    void anOrdinarySimpleNameUsagePassesTheGate() throws IOException {
        Path file = write("Simple.java", """
                package acme;
                import jakarta.ws.rs.Path;
                @Path("/accounts")
                class AccountResource {}
                """);

        assertThat(SourceNeedles.containsAny(file, 0,
                JaxrsEndpointArtifactExtractor.PARSE_NEEDLES)).isTrue();
    }

    @Test
    @DisplayName("a file with no JAX-RS token at all is rejected — the gate does something")
    void aFileWithNoJaxrsTokenIsRejected() throws IOException {
        // Without this the three tests above would pass on a gate that accepted everything, which
        // would be safe but would also mean the needle set was never exercised.
        Path file = write("Plain.java", """
                package acme;
                class Ordinary {
                    String hello() { return "hi"; }
                }
                """);

        assertThat(SourceNeedles.containsAny(file, 0,
                JaxrsEndpointArtifactExtractor.PARSE_NEEDLES)).isFalse();
    }

    @Test
    @DisplayName("the application extractor's needle also survives a fully-qualified usage")
    void theApplicationNeedleAlsoSurvivesAFullyQualifiedUsage() throws IOException {
        Path file = write("Api.java", """
                package acme;
                @jakarta.ws.rs.ApplicationPath("/api")
                class Api {}
                """);

        assertThat(file).content().doesNotContain("@ApplicationPath");
        assertThat(SourceNeedles.containsAny(file, 0,
                JaxrsApplicationArtifactExtractor.PARSE_NEEDLES)).isTrue();
    }
}
