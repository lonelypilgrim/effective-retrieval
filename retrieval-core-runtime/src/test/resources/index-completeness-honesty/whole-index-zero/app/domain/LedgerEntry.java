package app.domain;

/** Feature 345 fixture: a real .java file OUTSIDE the declared java source root. */
public class LedgerEntry {

    private final String accountId;
    private final long amountMinor;

    public LedgerEntry(String accountId, long amountMinor) {
        this.accountId = accountId;
        this.amountMinor = amountMinor;
    }

    public String accountId() {
        return accountId;
    }

    public long amountMinor() {
        return amountMinor;
    }
}
