package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Shared fixture-loading helpers for the web-xml plugin tests. */
final class WebXmlTestSupport {

    private WebXmlTestSupport() {
    }

    static byte[] fixture(String resourcePath) {
        try (InputStream in = WebXmlTestSupport.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("missing fixture: " + resourcePath);
            }
            return in.readAllBytes();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    static String fixtureText(String resourcePath) {
        return new String(fixture(resourcePath), StandardCharsets.UTF_8);
    }

    /** Extracts artifacts from a fixture, collecting emitted diagnostics into {@code diagnostics}. */
    static List<Artifact> extract(String resourcePath, String relativePath, List<Diagnostic> diagnostics) {
        WebXmlArtifactExtractor extractor = new WebXmlArtifactExtractor();
        return extractor.extractFromContent(relativePath, fixture(resourcePath), diagnostics::add);
    }

    static List<Diagnostic> newDiagnostics() {
        return new ArrayList<>();
    }
}
