CREATE TABLE carabo.document_ingestion_batch (
    id UUID PRIMARY KEY,
    business_code VARCHAR(50) NOT NULL REFERENCES carabo.tenant(business_code) ON DELETE RESTRICT,
    environment VARCHAR(20) NOT NULL,
    issuer_ruc VARCHAR(11) NOT NULL,
    source_sha256 VARCHAR(64) NOT NULL,
    cutoff_at TIMESTAMPTZ NOT NULL,
    confirmed_at TIMESTAMPTZ NOT NULL,
    actor_code VARCHAR(255) NOT NULL,
    producer_id UUID,
    UNIQUE (business_code, environment, source_sha256)
);

ALTER TABLE carabo.document
    ADD COLUMN ingestion_batch_id UUID REFERENCES carabo.document_ingestion_batch(id) ON DELETE RESTRICT,
    ADD COLUMN ingestion_row INTEGER,
    ADD CONSTRAINT document_ingestion_row CHECK (
        (ingestion_batch_id IS NULL AND ingestion_row IS NULL)
        OR (ingestion_batch_id IS NOT NULL AND ingestion_row IS NOT NULL AND ingestion_row BETWEEN 1 AND 100)
    ),
    ADD CONSTRAINT document_ingestion_batch_row_unique UNIQUE (ingestion_batch_id, ingestion_row);

CREATE INDEX document_ingestion_pending ON carabo.document (created_at, id)
    WHERE ingestion_batch_id IS NOT NULL AND status = 'QUEUED' AND sunat_ticket IS NULL;
