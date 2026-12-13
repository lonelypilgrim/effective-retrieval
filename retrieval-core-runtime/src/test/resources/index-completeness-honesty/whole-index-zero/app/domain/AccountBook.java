package app.domain;

import java.util.ArrayList;
import java.util.List;

/** Feature 345 fixture: a real .java file OUTSIDE the declared java source root. */
public class AccountBook {

    private final List<LedgerEntry> entries = new ArrayList<>();

    public void record(LedgerEntry entry) {
        entries.add(entry);
    }

    public int size() {
        return entries.size();
    }
}
