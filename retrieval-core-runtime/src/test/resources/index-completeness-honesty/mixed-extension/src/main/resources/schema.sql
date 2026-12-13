-- Feature 345 mixed-extension fixture: the single walked .sql file.
CREATE TABLE ledger_entry (
    id BIGINT PRIMARY KEY,
    account_id VARCHAR(64) NOT NULL,
    amount_minor BIGINT NOT NULL
);
