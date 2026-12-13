package com.example.gt;

import static com.example.gt.Util.helper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** STATIC_IMPORT + EXTERNAL_RECEIVER categories. */
public class StaticImportUser {

    /** STATIC_IMPORT: bare helper() resolved through a static import (no receiver scope). */
    public String viaStaticImport() {
        return helper();
    }

    /** EXTERNAL_RECEIVER: methods on JDK receivers — no project-local edge should be emitted. */
    public int viaExternalReceiver() {
        List<String> items = new ArrayList<>();
        items.add("a");
        LocalDate today = LocalDate.now();
        today.getDayOfMonth();
        return items.size();
    }
}
