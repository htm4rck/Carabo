-- Existing invoice UBL used the fixed value 0101. Preserve it on replay.
ALTER TABLE carabo.document ADD COLUMN operation_type VARCHAR(4) NOT NULL DEFAULT '0101'
    CHECK (operation_type IN ('0101', '0104'));
