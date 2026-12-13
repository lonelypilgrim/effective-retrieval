package app.domain;

/** Feature 345 fixture: a real .java file OUTSIDE the declared java source root. */
public class PostingRule {

    private final String ruleId;

    public PostingRule(String ruleId) {
        this.ruleId = ruleId;
    }

    public boolean appliesTo(LedgerEntry entry) {
        return entry != null && entry.amountMinor() != 0L;
    }

    public String ruleId() {
        return ruleId;
    }
}
