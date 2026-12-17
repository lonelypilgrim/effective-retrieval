package io.effective.retrieval.core.runtime.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One synchronous before/after pair. Never shared by requests or granted to a client. */
final class PublicationProof {
    @FunctionalInterface interface Check { void verify() throws Exception; }
    private byte[] seal;
    private boolean spent;

    void check(String purpose,String pin,Check first) throws Exception {
        if (spent) throw new IOException("proof already consumed");
        spent=true;
        var hash=MessageDigest.getInstance("SHA-256");
        for(String part:new String[]{purpose,pin}) {
            byte[] bytes=part.getBytes(UTF_8);
            hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            hash.update(bytes);
        }
        byte[] observed=hash.digest();
        if (seal==null) {
            first.verify();
            seal=observed;
            spent=false;
        } else if (!MessageDigest.isEqual(seal,observed)) {
            throw new IOException("publication changed");
        }
    }
}
