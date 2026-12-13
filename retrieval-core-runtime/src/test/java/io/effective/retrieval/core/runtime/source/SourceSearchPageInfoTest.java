package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 083 (T017, T017a / FR-001, FR-002, FR-007): the unified {@link PageInfo} envelope on
 * {@code search_source}. It is a COUNT-/BYTE-CAP tool — {@code omittedCount = total − returned} (no offset
 * skip) and it pages via narrow-query follow-up handles (cursor null). The byteEstimate is the EXACT
 * structural formula value (NOT the wire byte length). CONCISE is a documented NO-OP (the snippet IS the
 * evidence — no presentation-only prose field).
 */
class SourceSearchPageInfoTest {
    @TempDir
    Path projectRoot;

    private final SourceContentSearchService service = new SourceContentSearchService();

    @Test
    void mapsTotalReturnedHasMoreIntoPageInfoWithExactStructuralByteEstimate() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        write("src/B.java", "class B { void widget() {} }");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("widget"));

        PageInfo info = result.pageInfo();
        assertThat(info).isNotNull();
        assertThat(info.total()).isEqualTo(result.total());
        assertThat(info.returned()).isEqualTo(result.returned());
        assertThat(info.hasMore()).isEqualTo(result.hasMore());
        assertThat(info.omittedCount()).isEqualTo(result.total() - result.returned());
        assertThat(info.cursor()).isNull(); // narrow-query follow-up tool, not a cursor tool
        assertThat(info.byteEstimate()).isEqualTo(ResponseEstimator.sourceBytes(result.hits()));
        assertThat(info.tokenEstimate()).isEqualTo(ResponseEstimator.tokens(info.byteEstimate()));
    }

    @Test
    void overLimitReportsOmittedCountAsTotalMinusReturned() throws IOException {
        for (int i = 0; i < 6; i++) {
            write("src/F" + i + ".java", "class F" + i + " { void widget() {} }");
        }
        // cap to 2 results so total(6) > returned(2).
        SourceSearchRequest request = new SourceSearchRequest("widget", 2,
                SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE, SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES,
                SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH, null, null, null);

        SourceSearchResult result = service.search(projectRoot, request);

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isEqualTo(6);
        assertThat(info.returned()).isEqualTo(2);
        assertThat(info.hasMore()).isTrue();
        assertThat(info.omittedCount()).isEqualTo(4);
        assertThat(info.cursor()).isNull();
    }

    @Test
    void emptyResultIsAWellFormedZeroEnvelope() throws IOException {
        write("src/A.java", "class A {}");

        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("nomatchtoken"));

        PageInfo info = result.pageInfo();
        assertThat(info.total()).isZero();
        assertThat(info.returned()).isZero();
        assertThat(info.hasMore()).isFalse();
        assertThat(info.omittedCount()).isZero();
        assertThat(info.cursor()).isNull();
        assertThat(info.byteEstimate()).isEqualTo(2);
        assertThat(info.tokenEstimate()).isEqualTo(1);
    }

    @Test
    void emptyQueryDiagnosticResultStillCarriesAPageInfo() {
        SourceSearchResult result = service.search(projectRoot, new SourceSearchRequest("   "));

        assertThat(result.pageInfo()).isNotNull();
        assertThat(result.pageInfo().total()).isZero();
        assertThat(result.diagnostics()).isNotEmpty();
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
