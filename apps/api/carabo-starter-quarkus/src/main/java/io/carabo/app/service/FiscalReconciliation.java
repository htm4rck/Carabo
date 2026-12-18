package io.carabo.app.service;

import io.carabo.app.security.TenantContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;

@ApplicationScoped
public class FiscalReconciliation {
    @Inject EntityManager em;
    @Inject TenantContext caller;
    @Inject FiscalClock clock;

    private String business() {
        if (caller.userCode()==null || caller.roles().stream().noneMatch(r ->
            r.equalsIgnoreCase("SUPERVISOR_Carabo") || r.equalsIgnoreCase("ADMIN_Carabo") || r.equals("ROOT_PLATFORM")))
            throw new ForbiddenException();
        return caller.businessCode();
    }

    /** A single SQL statement fixes header, lines, adjustments, retentions and totals to the same snapshot. */
    @Transactional
    public String book(String period) {
        var company=business();
        YearMonth month;
        try { month = YearMonth.parse(period); }
        catch (RuntimeException ex) { throw new BadRequestException("Se requiere periodo YYYY-MM"); }
        if(month.getYear()<2000 || month.getYear()>2100) throw new BadRequestException("Periodo inválido");
        return (String)em.createNativeQuery("""
          WITH lines AS (
            SELECT d.id,d.doc_type,d.series,d.number,d.issue_date,d.currency,d.status,d.hash_code,d.external_id,
                   d.issuer_ruc,d.receiver_doc_type,d.receiver_doc,d.ref_doc_type,d.ref_series,d.ref_number,
                   d.tax_base,d.igv_amount,d.isc_amount,d.other_taxes,d.total,d.discount_total,d.operation_type,
                   CASE WHEN d.status NOT IN ('ACCEPTED','OBSERVED') THEN 0 WHEN d.doc_type='CREDIT_NOTE' THEN -1 ELSE 1 END AS factor,
                   coalesce((SELECT jsonb_agg(r.evidence ORDER BY payment_ref)
                     FROM carabo.retention_receipt r WHERE r.document_id=d.id AND r.business_code=d.business_code),'[]') AS retentions
              FROM carabo.document d WHERE d.business_code=:business AND d.issue_date>=:start AND d.issue_date<:finish
              AND d.doc_type IN ('INVOICE','RECEIPT','CREDIT_NOTE','DEBIT_NOTE')
          ), balances AS (
            SELECT currency,count(*) rows_count,count(*) FILTER (WHERE factor=0) excluded,
              sum(factor*tax_base) AS base,sum(factor*igv_amount) AS igv,
              sum(factor*coalesce(isc_amount,0)) AS isc,sum(factor*coalesce(other_taxes,0)) AS other,
              sum(factor*total) AS amount FROM lines GROUP BY currency
          )
          SELECT cast(jsonb_build_object('schema','carabo.sales-reconciliation.v1',
            'businessCode',cast(:business AS text),'month',cast(:period AS text),'submission',false,
            'rows',coalesce((SELECT jsonb_agg(to_jsonb(l) ORDER BY issue_date,series,number,id) FROM lines l),'[]'),
            'balances',coalesce((SELECT jsonb_agg(to_jsonb(b) ORDER BY currency) FROM balances b),'[]')) AS text)
          """).setParameter("business",company).setParameter("period",period)
            .setParameter("start",month.atDay(1)).setParameter("finish",month.plusMonths(1).atDay(1)).getSingleResult();
    }

    @Transactional
    public String retention(UUID documentId, String payment, byte[] bytes) {
        var company=business();
        if(bytes==null || bytes.length==0 || bytes.length>1_048_576 || documentId==null || payment==null ||
                !payment.matches("[A-Za-z0-9._:-]{1,150}")) throw new BadRequestException("Referencia o archivo de pago inválido");
        var hash=ExternalFiscalArtifacts.sha256(bytes);
        var matched=em.createNativeQuery("""
          SELECT 1 FROM carabo.document d JOIN carabo.tenant t USING(business_code)
          JOIN carabo.document_ingestion_batch b ON b.id=d.ingestion_batch_id AND b.business_code=d.business_code
          WHERE d.id=:id AND d.business_code=:bc AND t.active AND t.country_code='PE' AND t.environment='BETA'
            AND b.environment=t.environment AND d.issuer_ruc=t.issuer_ruc AND d.issuer_ruc=b.issuer_ruc FOR UPDATE OF d
          """).setParameter("id",documentId).setParameter("bc",company).getResultList();
        if(matched.isEmpty())throw new NotFoundException("Documento no disponible en este perfil");
        var previous=em.createNativeQuery("""
            SELECT cast(evidence AS text) FROM carabo.retention_receipt WHERE business_code=:bc AND payment_ref=:ref
            AND document_id=:id AND evidence->>'sourceSha256'=:hash
            """).setParameter("bc",company).setParameter("ref",payment).setParameter("id",documentId)
            .setParameter("hash",hash).getResultList();
        if(!previous.isEmpty())return previous.getFirst().toString();
        var candidates=em.createNativeQuery("""
          SELECT c.signer_sha256,c.agent_ruc,d.issuer_ruc,d.series||'-'||lpad(cast(d.number AS text),8,'0'),
            d.issue_date,p.payment_date,d.total,p.gross,p.retained,
            coalesce((SELECT sum(confirmed.gross) FROM carabo.retention_receipt applied
              JOIN carabo.retention_payment confirmed USING(business_code,payment_ref)
              WHERE applied.business_code=d.business_code AND applied.document_id=d.id),0)
          FROM carabo.document d JOIN carabo.retention_payment p ON p.document_id=d.id AND p.business_code=d.business_code
          JOIN carabo.retention_contract c ON c.business_code=d.business_code AND c.version=p.version
          WHERE d.id=:id AND d.business_code=:bc AND p.payment_ref=:ref AND p.xml_sha256=:hash
            AND d.doc_type='INVOICE' AND d.status IN ('ACCEPTED','OBSERVED') AND d.currency='PEN' AND d.operation_type='0101'
            AND d.total>700 AND d.igv_amount>0 AND d.receiver_doc_type='6' AND d.receiver_doc=c.agent_ruc
            AND c.enabled AND p.payment_date BETWEEN c.start_date AND c.end_date AND p.payment_date BETWEEN d.issue_date AND :today
            AND EXISTS (SELECT 1 FROM carabo.document_line l WHERE l.document_id=d.id)
            AND NOT EXISTS (SELECT 1 FROM carabo.document_line l WHERE l.document_id=d.id AND l.affectation_code IS DISTINCT FROM '10')
            AND NOT EXISTS (SELECT 1 FROM carabo.document n WHERE n.business_code=d.business_code AND n.ref_series=d.series
                AND n.ref_number=d.number AND n.status IN ('ACCEPTED','OBSERVED'))
          FOR SHARE OF c,p
          """).setParameter("id",documentId).setParameter("bc",company).setParameter("ref",payment)
            .setParameter("hash",hash).setParameter("today",clock.today()).getResultList();
        if(candidates.size()!=1)throw new BadRequestException("Falta autorización, pago conciliado o factura elegible");
        Object[] r=(Object[])candidates.getFirst();
        var gross=(BigDecimal)r[7];
        var retained=gross.multiply(new BigDecimal("0.03")).setScale(2,RoundingMode.HALF_UP);
        if(retained.compareTo((BigDecimal)r[8])!=0 || gross.add((BigDecimal)r[9]).compareTo((BigDecimal)r[6])>0)
            throw new BadRequestException("El importe retenido o el saldo no concilia");
        var certificate=RetentionEvidence.verify(new String(bytes,StandardCharsets.UTF_8),r[0].toString(),r[1].toString(),r[2].toString(),
                r[3].toString(),LocalDate.parse(r[4].toString()),LocalDate.parse(r[5].toString()),(BigDecimal)r[6],gross,retained);
        var saved=em.createNativeQuery("""
          WITH inserted AS (
            INSERT INTO carabo.retention_receipt (business_code,payment_ref,document_id,agent_ruc,certificate_number,posted_by,evidence)
            SELECT p.business_code,p.payment_ref,p.document_id,c.agent_ruc,:cre,:actor,
              jsonb_build_object('profile','PE_IGV_RETENTION_BETA_V1','documentId',p.document_id,'agent',c.agent_ruc,
                 'certificate',cast(:cre AS text),'payment',p.payment_ref,'confirmation',p.confirmation_ref,'date',p.payment_date,
                 'currency','PEN','base',p.gross,'ratePercent',3,'retained',p.retained,'net',p.gross-p.retained,
                 'version',c.version,'owner',c.owner_reference,'sourceSha256',p.xml_sha256)
            FROM carabo.retention_payment p JOIN carabo.retention_contract c USING(business_code,version)
            WHERE p.business_code=:bc AND p.payment_ref=:ref AND p.document_id=:id
            ON CONFLICT DO NOTHING RETURNING evidence
          ) SELECT cast(evidence AS text) FROM inserted
          """).setParameter("bc",company).setParameter("ref",payment).setParameter("id",documentId)
            .setParameter("cre",certificate).setParameter("actor",caller.userCode()).getResultList();
        if(saved.isEmpty())throw new WebApplicationException("Referencia de retención utilizada",409);
        return saved.getFirst().toString();
    }
}
