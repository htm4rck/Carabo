package io.carabo.app.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.carabo.app.security.TenantContext;
import io.carabo.core.dto.EmitDocumentRequest;
import io.carabo.core.entity.Document;
import io.carabo.core.entity.DocumentIngestionBatch;
import io.carabo.core.entity.Tenant;
import io.carabo.core.enums.DocumentStatus;
import io.carabo.core.validation.DocumentValidator;
import io.carabo.domain.RuleViolation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;

@ApplicationScoped
public class DocumentBatchIngestion {
    static final String FISCAL_IDENTITY = "CPE_FISCAL_IDENTITY";

    @Inject EntityManager em;
    @Inject TenantContext caller;
    @Inject IntegrationBatchPreview preview;
    @Inject FiscalClock clock;
    @Inject ObjectMapper mapper;
    @Inject IdempotencyService keys;
    @Inject DocumentService documents;

    private final DocumentValidator validator = new DocumentValidator();

    public record Confirmation(Receipt receipt, boolean created) {}
    public record Receipt(String format, String intent, UUID batchId, String businessCode, String environment,
                          String issuerRuc, String sourceSha256, Instant cutoffAt, Instant confirmedAt,
                          List<Row> rows, List<Total> totals) {}
    public record Row(int row, String externalId, String sourceDocId, UUID documentId, String documentType,
                      String series, int number, LocalDate issueDate, String status, String currency, String taxBase,
                      String igv, String total, String xmlDigest, String detail, String xmlUrl, String cdrUrl) {}
    public record Total(String currency, String documentType, String status, int documents, String taxBase,
                        String igv, String total) {}
    private record TotalKey(String currency, String type, String status) {}
    private record Amounts(int documents, BigDecimal base, BigDecimal igv, BigDecimal total) {
        Amounts plus(Document row) {
            return new Amounts(documents + 1, base.add(row.getTaxBase()), igv.add(row.getIgvAmount()), total.add(row.getTotal()));
        }
    }

    @Transactional
    public Confirmation confirm(byte[] file, String suppliedHash, String intent) {
        if (!IntegrationBatchPreview.INTENT.equals(intent)) {
            throw new RuleViolation("BATCH_CONFIRMATION_REQUIRED",
                "Confirma la intención de emitir con X-Confirm-Intent: TO_ISSUE", RuleViolation.Kind.INVALID);
        }
        String hash = preview.checkedHash(file, suppliedHash);
        Tenant tenant = em.find(Tenant.class, caller.tenant().getId(), LockModeType.PESSIMISTIC_READ);
        if (tenant == null || !tenant.isActive()) throw missing();
        String business = tenant.getBusinessCode();
        keys.lock("CPE_INGESTION_BATCH", business, tenant.getEnvironment() + ":" + hash);
        var previous = em.createQuery("""
            SELECT b FROM DocumentIngestionBatch b WHERE b.businessCode = :business
            AND b.environment = :environment AND b.sourceSha256 = :hash
            """, DocumentIngestionBatch.class).setParameter("business", business)
            .setParameter("environment", tenant.getEnvironment()).setParameter("hash", hash).getResultList();
        if (!previous.isEmpty()) {
            var retained = previous.getFirst();
            if (!canRead(retained)) throw conflict("Ya existe un lote con este archivo en la empresa y ambiente");
            return new Confirmation(receipt(retained), false);
        }
        if (caller.userCode() != null) DocumentService.requireManualCapture(em, business);
        var batchInput = preview.inspect(file, hash, business, tenant.getEnvironment(), clock.today());
        if (!batchInput.report().valid()) {
            throw new WebApplicationException(Response.status(422).type("application/json")
                .entity(batchInput.report()).build());
        }

        var batch = new DocumentIngestionBatch();
        batch.id = UUID.randomUUID();
        batch.businessCode = business;
        batch.environment = tenant.getEnvironment();
        batch.issuerRuc = tenant.getIssuerRuc();
        batch.sourceSha256 = hash;
        batch.cutoffAt = batchInput.report().cutoffAt();
        batch.confirmedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        batch.producerId = caller.producerId();
        batch.actorCode = batch.producerId == null ? caller.userCode() : batch.producerId.toString();
        List<Document> pending = new ArrayList<>();
        for (JsonNode node : batchInput.documents()) {
            int row = pending.size() + 1;
            pending.add(document(node, tenant, batch, row));
        }
        List<String> identifiers = new ArrayList<>(pending.size() * 2);
        for (Document doc : pending) {
            identifiers.add(doc.getExternalId());
            identifiers.add(doc.getSourceDocId());
        }
        keys.lock("DOCUMENT", business, identifiers.toArray(String[]::new));
        keys.lock(FISCAL_IDENTITY, business,
            pending.stream().map(doc -> fiscalIdentity(doc.getSeries(), doc.getNumber())).toArray(String[]::new));

        for (Document doc : pending) {
            requireUnregistered(tenant, doc);
            if (doc.getRefSeries() != null) {
                for (Document original : pending) {
                    if (doc.getRefSeries().equals(original.getSeries()) && doc.getRefNumber().equals(original.getNumber())
                        && !doc.getRefDocType().equals(original.getDocType().sunatCode())) {
                        throw invalidRow(doc.getIngestionRow(), "El tipo del comprobante referenciado difiere de la fila original");
                    }
                }
            }
            documents.captureFiscalRoute(doc, tenant, batch.confirmedAt);
        }
        em.persist(batch);
        for (Document doc : pending) em.persist(doc);
        try {
            em.flush();
        } catch (ConstraintViolationException error) {
            if ("23505".equals(error.getSQLState())) {
                throw conflict("Otra solicitud registró una identidad fiscal o referencia del lote");
            }
            throw error;
        }
        return new Confirmation(receipt(batch), true);
    }

    public Receipt find(UUID id) {
        var batch = em.find(DocumentIngestionBatch.class, id);
        if (batch == null || !caller.businessCode().equals(batch.businessCode) || !canRead(batch)) throw missing();
        return receipt(batch);
    }

    private boolean canRead(DocumentIngestionBatch batch) {
        return caller.producerId() == null || caller.producerId().equals(batch.producerId);
    }

    private Document document(JsonNode payload, Tenant tenant, DocumentIngestionBatch batch, int row) {
        Document doc;
        try {
            var req = mapper.treeToValue(payload, EmitDocumentRequest.class);
            req.setExternalId(IdempotencyService.normalize(req.getExternalId()));
            req.setSourceDocId(IdempotencyService.normalize(req.getSourceDocId()));
            req.setBusinessCode(batch.businessCode);
            req.setProducerId(batch.producerId == null ? null : batch.producerId.toString());
            req.setProducerCode(caller.producerCode());
            doc = documents.buildDocument(req, tenant);
        } catch (JsonProcessingException | IllegalArgumentException | ArithmeticException error) {
            throw invalidRow(row, "Campos fiscales inválidos");
        }
        var issues = validator.validateStructure(doc);
        if (!issues.isEmpty()) throw invalidRow(row, String.join(" | ", issues));
        if (doc.getTotal().precision() > 18 || doc.getDiscountTotal().precision() > 18) {
            throw invalidRow(row, "El total fiscal excede la precisión de Carabo");
        }
        doc.setIngestionBatch(batch.id, row);
        doc.setStatus(DocumentStatus.QUEUED);
        return doc;
    }

    private void requireUnregistered(Tenant tenant, Document doc) {
        boolean occupied = em.createQuery("""
            SELECT count(d) FROM Document d WHERE d.businessCode = :business
            AND (d.externalId = :external OR d.sourceDocId = :source OR (d.series = :series AND d.number = :number))
            """, Long.class).setParameter("business", doc.getBusinessCode())
            .setParameter("external", doc.getExternalId()).setParameter("source", doc.getSourceDocId())
            .setParameter("series", doc.getSeries()).setParameter("number", doc.getNumber()).getSingleResult() > 0;
        if (occupied) throw conflict("Fila " + doc.getIngestionRow() + ": identidad fiscal o referencia ya registrada");
        boolean archived = !em.createNativeQuery("""
            SELECT 1 FROM carabo.external_document_archive WHERE business_code = :business AND environment = :environment
            AND issuer_ruc = :issuer AND series = :series AND number = :number
            """).setParameter("business", doc.getBusinessCode()).setParameter("environment", tenant.getEnvironment())
            .setParameter("issuer", doc.getIssuerRuc()).setParameter("series", doc.getSeries())
            .setParameter("number", doc.getNumber()).setMaxResults(1).getResultList().isEmpty();
        if (archived) throw conflict("Fila " + doc.getIngestionRow() + ": la identidad fiscal ya está en custodia externa");
    }

    static String fiscalIdentity(String series, int number) {
        return series + "-" + number;
    }

    private Receipt receipt(DocumentIngestionBatch batch) {
        var rows = em.createQuery("FROM Document d WHERE d.ingestionBatchId = :id ORDER BY d.ingestionRow", Document.class)
            .setParameter("id", batch.id).getResultList();
        var amounts = new LinkedHashMap<TotalKey, Amounts>();
        var reported = new ArrayList<Row>(rows.size());
        for (Document doc : rows) {
            String type = doc.getDocType().sunatCode();
            String status = doc.getStatus().name();
            String base = "/documents/" + doc.getId();
            reported.add(new Row(doc.getIngestionRow(), doc.getExternalId(), doc.getSourceDocId(), doc.getId(),
                type, doc.getSeries(), doc.getNumber(), doc.getIssueDate(), status, doc.getCurrency(),
                doc.getTaxBase().toPlainString(), doc.getIgvAmount().toPlainString(), doc.getTotal().toPlainString(),
                doc.getHashCode(), doc.getSunatResponse(), base + "/xml", base + "/cdr"));
            var key = new TotalKey(doc.getCurrency(), type, status);
            amounts.compute(key, (ignored, total) -> (total == null
                ? new Amounts(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO) : total).plus(doc));
        }
        var totals = amounts.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            var amount = entry.getValue();
            return new Total(key.currency(), key.type(), key.status(), amount.documents(),
                amount.base().toPlainString(), amount.igv().toPlainString(), amount.total().toPlainString());
        }).toList();
        return new Receipt(IntegrationBatchPreview.FORMAT, IntegrationBatchPreview.INTENT, batch.id, batch.businessCode,
            batch.environment, batch.issuerRuc, batch.sourceSha256, batch.cutoffAt, batch.confirmedAt, List.copyOf(reported), totals);
    }

    private WebApplicationException invalidRow(int row, String message) {
        return new WebApplicationException(Response.status(422).type("application/json")
            .entity(new RejectedRow(row, message)).build());
    }

    public record RejectedRow(int row, String error) {}

    private RuleViolation conflict(String message) {
        return new RuleViolation("BATCH_IDENTITY_CONFLICT", message, RuleViolation.Kind.CONFLICT);
    }

    private RuleViolation missing() {
        return new RuleViolation("BATCH_NOT_FOUND", "Lote no disponible", RuleViolation.Kind.MISSING);
    }
}
