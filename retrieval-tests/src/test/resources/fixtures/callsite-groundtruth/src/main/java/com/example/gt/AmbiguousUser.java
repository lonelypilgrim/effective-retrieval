package com.example.gt;

import com.example.gt.a.*;
import com.example.gt.b.*;

/**
 * AMBIGUOUS_TYPE: the receiver is typed by the simple name {@code Thing}, which two on-demand imports
 * supply ({@code com.example.gt.a.Thing} and {@code com.example.gt.b.Thing}) — the ambiguity javac
 * itself reports. The resolver cannot pick one project-local type → emits
 * {@code java.ambiguous_call_reference} and NO link.
 *
 * <p>Feature 468: this fixture used to import {@code com.example.gt.a.Thing} explicitly. Java's scope
 * order makes that import decide the name, so the call is not ambiguous and now links to
 * {@code a.Thing#act()}; the ambiguity moved to the two on-demand imports.
 */
public class AmbiguousUser {

    public void ambiguousCall(Thing thing) {
        thing.act();
    }
}
