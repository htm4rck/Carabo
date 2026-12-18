package io.carabo.app.service;

import io.carabo.app.security.CredentialCipher;
import io.carabo.app.security.TenantContext;
import io.carabo.core.entity.Tenant;
import io.carabo.domain.RuleViolation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.ServiceUnavailableException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

import static io.carabo.app.service.ExternalFiscalArtifacts.*;

@ApplicationScoped
public class ExternalDocumentArchive {
    private static final String METADATA = """
        SELECT id, business_code, environment, source_kind, source_code, external_id, actor_code,
            issuer_ruc, doc_type, series, number, to_jsonb(issue_date) #>> '{}' AS issue_date, currency,
            payable_amount, xml_sha256, to_jsonb(received_at) #>> '{}' AS received_at, cdr_sha256,
            cdr_code, cdr_media_type, to_jsonb(cdr_received_at) #>> '{}' AS cdr_received_at, cdr_actor_code
        FROM carabo.external_document_archive
        """;
    private static final String ACCESS = """
        WHERE business_code = :business AND environment = :environment
        AND (CAST(:producer AS uuid) IS NULL OR producer_id = :producer)
        """;

    @Inject EntityManager em;
    @Inject CredentialCipher cipher;
    @Inject TenantContext caller;
    @Inject IdempotencyService keys;

    public record ImportRequest(String kind, String environment, String sourceCode, String externalId,
                                Artifact xml, Artifact cdr) {}
    public record Metadata(UUID id, String businessCode, String environment, String sourceKind, String sourceCode,
                           String externalId, String receivedBy, String issuerRuc, String documentType, String series,
                           int number, LocalDate issueDate, String currency, BigDecimal payableAmount,
                           String xmlSha256, String receivedAt, String cdrSha256, String cdrCode, String cdrMediaType,
                           String cdrReceivedAt, String cdrReceivedBy, String receiptStatus, String verification) {}
    public record SaveResult(Metadata document, boolean created) {}
    public record Download(byte[] bytes, String mediaType, String fileName) {}

    @Transactional
    public SaveResult archive(ImportRequest request) {
        Tenant tenant = caller.tenant();
        if (request == null || !"ALREADY_ISSUED".equals(request.kind())
            || !Objects.equals(tenant.getEnvironment(), request.environment())) {
            throw invalid("El tipo debe ser ALREADY_ISSUED y el ambiente debe coincidir con la empresa activa");
        }
        if (request.externalId() == null || !request.externalId().matches("[a-zA-Z0-9][a-zA-Z0-9_./:-]{0,159}")) {
            throw invalid("Identificador externo inválido");
        }
        UUID producer = caller.producerId();
        String sourceKind = producer == null ? "OPERATOR" : "PRODUCER";
        String source = producer == null ? request.sourceCode() : caller.producerCode();
        String actor = producer == null ? caller.userCode() : producer.toString();
        if (source == null || !source.matches("[a-z0-9][a-z0-9_-]{2,49}") || actor == null || actor.length() > 255
            || (producer != null && request.sourceCode() != null && !source.equals(request.sourceCode()))) {
            throw invalid("El origen debe coincidir con la credencial o identificarse en la carga del administrador");
        }
        byte[] xml = checkedBytes(request.xml(), "XML");
        Identity identity = identity(xml);
        if (!identity.issuer().equals(tenant.getIssuerRuc())) throw invalid("El RUC del XML difiere de la empresa activa");
        Receipt cdr = request.cdr() == null ? null : receipt(checkedBytes(request.cdr(), "CDR"), identity);
        keys.lock(DocumentBatchIngestion.FISCAL_IDENTITY, tenant.getBusinessCode(),
            DocumentBatchIngestion.fiscalIdentity(identity.series(), identity.number()));
        var confirmed = em.createNativeQuery("""
            SELECT 1 FROM carabo.document d JOIN carabo.document_ingestion_batch b ON b.id = d.ingestion_batch_id
            WHERE d.business_code = :business AND b.environment = :environment AND b.issuer_ruc = :issuer
            AND d.series = :series AND d.number = :number
            """).setParameter("business", tenant.getBusinessCode()).setParameter("environment", tenant.getEnvironment())
            .setParameter("issuer", identity.issuer()).setParameter("series", identity.series())
            .setParameter("number", identity.number()).setMaxResults(1).getResultList();
        if (!confirmed.isEmpty()) throw conflict();

        UUID id = UUID.randomUUID();
        int inserted = em.createNativeQuery("""
            INSERT INTO carabo.external_document_archive (
                id, business_code, environment, source_kind, source_code, actor_code, producer_id, external_id,
                issuer_ruc, doc_type, series, number, issue_date, currency, payable_amount, xml_sha256, xml_ciphertext
            ) VALUES (
                :id, :business, :environment, :kind, :source, :actor, :producer, :externalId,
                :ruc, :type, :series, :number, :date, :currency, :amount, :sha, :ciphertext
            ) ON CONFLICT DO NOTHING
            """)
            .setParameter("id", id).setParameter("business", tenant.getBusinessCode())
            .setParameter("environment", tenant.getEnvironment()).setParameter("kind", sourceKind)
            .setParameter("source", source).setParameter("actor", actor).setParameter("producer", producer)
            .setParameter("externalId", request.externalId()).setParameter("ruc", identity.issuer())
            .setParameter("type", identity.type()).setParameter("series", identity.series())
            .setParameter("number", identity.number()).setParameter("date", identity.date())
            .setParameter("currency", identity.currency()).setParameter("amount", identity.amount())
            .setParameter("sha", request.xml().sha256())
            .setParameter("ciphertext", encrypt(tenant.getId(), id, "xml", request.xml().base64())).executeUpdate();

        var existing = scoped(METADATA + ACCESS + """
             AND source_kind = :kind AND source_code = :source AND external_id = :externalId FOR UPDATE
            """).setParameter("kind", sourceKind).setParameter("source", source)
            .setParameter("externalId", request.externalId()).getResultList();
        if (existing.isEmpty()) throw conflict();
        Metadata stored = metadata((Tuple) existing.getFirst());
        if (!request.xml().sha256().equals(stored.xmlSha256())) throw conflict();
        if (cdr != null) {
            String cdrHash = request.cdr().sha256();
            if (stored.cdrSha256() == null) {
                em.createNativeQuery("""
                    UPDATE carabo.external_document_archive SET cdr_sha256 = :sha, cdr_ciphertext = :ciphertext,
                        cdr_media_type = :mediaType, cdr_code = :code, cdr_received_at = CURRENT_TIMESTAMP,
                        cdr_actor_code = :actor
                    WHERE id = :id AND cdr_sha256 IS NULL
                    """).setParameter("sha", cdrHash).setParameter("mediaType", cdr.mediaType())
                    .setParameter("code", cdr.code()).setParameter("id", stored.id()).setParameter("actor", actor)
                    .setParameter("ciphertext", encrypt(tenant.getId(), stored.id(), "cdr", request.cdr().base64()))
                    .executeUpdate();
                stored = find(stored.id());
            } else if (!cdrHash.equals(stored.cdrSha256())) {
                throw conflict();
            }
        }
        return new SaveResult(stored, inserted == 1);
    }

    public Metadata find(UUID id) {
        var rows = scoped(METADATA + ACCESS + " AND id = :id").setParameter("id", id).getResultList();
        if (rows.isEmpty()) throw missing();
        return metadata((Tuple) rows.getFirst());
    }

    public Download original(UUID id, boolean receipt) {
        Metadata stored = find(id);
        String expected = receipt ? stored.cdrSha256() : stored.xmlSha256();
        if (expected == null) throw missing();
        String part = receipt ? "cdr" : "xml";
        var rows = em.createNativeQuery("""
            SELECT CASE WHEN :receipt THEN cdr_ciphertext ELSE xml_ciphertext END
            FROM carabo.external_document_archive
            """ + ACCESS + " AND id = :id")
            .setParameter("receipt", receipt).setParameter("id", id)
            .setParameter("business", caller.businessCode()).setParameter("environment", caller.tenant().getEnvironment())
            .setParameter("producer", caller.producerId()).getResultList();
        if (rows.isEmpty()) throw missing();
        byte[] original;
        try {
            original = Base64.getDecoder().decode(cipher.decrypt(caller.tenant().getId(), cipherField(id, part),
                (String) rows.getFirst()));
        } catch (IllegalArgumentException | IllegalStateException error) {
            throw storageUnavailable();
        }
        if (!expected.equals(sha256(original))) throw storageUnavailable();
        String type = receipt ? stored.cdrMediaType() : "application/xml";
        String extension = "application/zip".equals(type) ? ".zip" : ".xml";
        String base = stored.issuerRuc() + "-" + stored.documentType() + "-" + stored.series() + "-" + stored.number();
        return new Download(original, type, (receipt ? "R-" : "") + base + extension);
    }

    private jakarta.persistence.Query scoped(String sql) {
        return em.createNativeQuery(sql, Tuple.class)
            .setParameter("business", caller.businessCode()).setParameter("environment", caller.tenant().getEnvironment())
            .setParameter("producer", caller.producerId());
    }

    private Metadata metadata(Tuple row) {
        String cdrCode = row.get("cdr_code", String.class);
        return new Metadata(row.get("id", UUID.class), row.get("business_code", String.class),
            row.get("environment", String.class), row.get("source_kind", String.class), row.get("source_code", String.class),
            row.get("external_id", String.class), row.get("actor_code", String.class), row.get("issuer_ruc", String.class),
            row.get("doc_type", String.class), row.get("series", String.class), row.get("number", Integer.class),
            LocalDate.parse(row.get("issue_date", String.class)), row.get("currency", String.class),
            row.get("payable_amount", BigDecimal.class), row.get("xml_sha256", String.class),
            row.get("received_at", String.class), row.get("cdr_sha256", String.class), cdrCode,
            row.get("cdr_media_type", String.class), row.get("cdr_received_at", String.class),
            row.get("cdr_actor_code", String.class), cdrCode == null ? "PENDING_CDR" : "CDR_PROVIDED",
            "STRUCTURAL_ONLY");
    }

    private String encrypt(UUID tenantId, UUID archiveId, String part, String value) {
        try {
            return cipher.encrypt(tenantId, cipherField(archiveId, part), value);
        } catch (IllegalStateException error) {
            throw storageUnavailable();
        }
    }

    private String cipherField(UUID archiveId, String part) {
        return "external-archive:" + archiveId + ":" + part;
    }

    private RuleViolation conflict() {
        return new RuleViolation("EXTERNAL_DOCUMENT_CONFLICT",
            "Ya existe un expediente con esta identidad fiscal o referencia externa y distinta evidencia",
            RuleViolation.Kind.CONFLICT);
    }

    private RuleViolation missing() {
        return new RuleViolation("EXTERNAL_DOCUMENT_NOT_FOUND", "Expediente o evidencia no disponible",
            RuleViolation.Kind.MISSING);
    }

    private ServiceUnavailableException storageUnavailable() {
        return new ServiceUnavailableException("El almacén seguro de evidencia fiscal no está disponible");
    }
}
