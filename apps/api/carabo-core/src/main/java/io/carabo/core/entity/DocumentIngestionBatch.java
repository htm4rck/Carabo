package io.carabo.core.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "document_ingestion_batch", schema = "carabo")
public class DocumentIngestionBatch {
    @Id
    public UUID id;
    @Column(name = "business_code", nullable = false, length = 50)
    public String businessCode;
    @Column(nullable = false, length = 20)
    public String environment;
    @Column(name = "issuer_ruc", nullable = false, length = 11)
    public String issuerRuc;
    @Column(name = "source_sha256", nullable = false, length = 64)
    public String sourceSha256;
    @Column(name = "cutoff_at", nullable = false)
    public Instant cutoffAt;
    @Column(name = "confirmed_at", nullable = false)
    public Instant confirmedAt;
    @Column(name = "actor_code", nullable = false, length = 255)
    public String actorCode;
    @Column(name = "producer_id")
    public UUID producerId;
}
