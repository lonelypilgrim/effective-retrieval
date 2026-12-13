-- Feature 121 scorecard fixture — typed db.table source for the table-ranking probe (T018).
-- sql-schema's DEFAULT root is "db" (SqlSchemaConfig.DEFAULT), so this file is indexed with no
-- profile override. A table-name search must return the canonical typed db.table artifact at rank-1.
CREATE TABLE INVOICE (
    id BIGINT PRIMARY KEY,
    customer VARCHAR(255),
    amount INTEGER DEFAULT 0
);
