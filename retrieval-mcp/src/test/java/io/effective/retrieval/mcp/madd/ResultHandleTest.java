package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResultHandleTest {

    @Test
    void mintsPrefixedBase64UrlNoPaddingHandle() {
        String handle = ResultHandle.mint();
        assertThat(handle).startsWith("rh_");
        assertThat(handle).isNotBlank();
        String body = handle.substring("rh_".length());
        // base64url, no padding: no '+' '/' or '=' characters.
        assertThat(body).doesNotContain("+", "/", "=");
        // 20 random bytes → base64url length 27 (no padding).
        assertThat(body).hasSize(27);
        // Decodes back to exactly 20 bytes of entropy.
        byte[] decoded = Base64.getUrlDecoder().decode(body);
        assertThat(decoded).hasSize(20);
    }

    @Test
    void noCollisionAcross10kMints() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            assertThat(seen.add(ResultHandle.mint())).as("mint #%d collided", i).isTrue();
        }
    }

    @Test
    void looksLikeHandleChecksPrefix() {
        assertThat(ResultHandle.looksLikeHandle(ResultHandle.mint())).isTrue();
        assertThat(ResultHandle.looksLikeHandle("rh_")).isFalse();
        assertThat(ResultHandle.looksLikeHandle("nope")).isFalse();
        assertThat(ResultHandle.looksLikeHandle(null)).isFalse();
    }
}
