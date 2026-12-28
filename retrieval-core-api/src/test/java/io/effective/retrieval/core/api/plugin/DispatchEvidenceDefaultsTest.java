package io.effective.retrieval.core.api.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A pre-dispatch plugin can provide a receiver observation without proving a signature or wiring. */
class DispatchEvidenceDefaultsTest {
    @Test void legacySyntaxProvidesNoDispatchCapability() {
        var use = new ServiceSyntax.Use("port", "p.Port", 3, "save", 5, 10, false);
        ServiceSyntax legacy = (method, source, indexed) -> Optional.of(
                new ServiceSyntax.Member(List.of(), indexed.test("p.Port"), List.of(), List.of(use)));
        assertThat(legacy.receiverUses(null, "fixture", "p.Port"::equals)).containsExactly(use);
        assertThat(legacy.receiverUses(null, "fixture", ignored -> false)).isEmpty();
        assertThat(legacy.qualifiedObservation(null, "fixture", use, null)).isFalse();
        assertThat(legacy.dispatch()).isEmpty();
    }

    @Test void legacyMarkerRecognitionAloneCannotAuthorizeQualifierHints() {
        ServiceSyntax.Wiring legacy = name -> Optional.of("recognized");
        assertThat(legacy.marker("custom.Injected")).contains("recognized");
        assertThat(legacy.injection()).isEmpty();
    }
}
