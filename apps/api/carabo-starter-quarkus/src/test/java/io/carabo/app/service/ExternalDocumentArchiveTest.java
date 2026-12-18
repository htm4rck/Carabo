package io.carabo.app.service;

import io.carabo.app.security.CredentialCipher;
import io.carabo.app.security.TenantContext;
import io.carabo.core.entity.Tenant;
import io.carabo.domain.BusinessScope;
import io.carabo.domain.RuleViolation;
import io.carabo.domain.producer.Producer;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExternalDocumentArchiveTest {
    private static final String RUC = "20123456789";
    private static final String BUSINESS = "B" + RUC;
    @TempDir Path secrets;
    private String container;
    private EntityManagerFactory database;
    private CredentialCipher cipher;

    @BeforeAll
    void startDatabase() throws Exception {
        container = "carabo-archive-test-" + UUID.randomUUID().toString().substring(0, 8);
        String password = UUID.randomUUID().toString();
        docker("run", "--rm", "-d", "--name", container, "-e", "POSTGRES_PASSWORD=" + password,
            "-p", "127.0.0.1::5432", "postgres:16-alpine");
        String port = docker("port", container, "5432/tcp").strip().split(":")[1];
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        for (int attempt = 0; attempt < 40; attempt++) {
            try (var connection = DriverManager.getConnection(url, "postgres", password)) {
                break;
            } catch (java.sql.SQLException retry) {
                if (attempt == 39) throw retry;
                Thread.sleep(100);
            }
        }
        try (var connection = DriverManager.getConnection(url, "postgres", password);
             var statement = connection.createStatement(); var files = Files.list(Path.of("../../../migrations"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".sql"))
                .filter(path -> !path.getFileName().toString().startsWith("002-")).sorted().toList()) {
                statement.execute(Files.readString(file));
            }
        }
        database = new Configuration().addAnnotatedClass(Tenant.class)
            .setProperty("hibernate.connection.url", url).setProperty("hibernate.connection.username", "postgres")
            .setProperty("hibernate.connection.password", password).setProperty("hibernate.connection.pool_size", "6")
            .setProperty("hibernate.hbm2ddl.auto", "validate").buildSessionFactory();
    }

    @BeforeEach
    void seed() throws Exception {
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        Files.writeString(secrets.resolve("archive-key"), Base64.getEncoder().encodeToString(key));
        cipher = new CredentialCipher();
        var path = CredentialCipher.class.getDeclaredField("basePath");
        path.setAccessible(true);
        path.set(cipher, secrets.toString());
        var reference = CredentialCipher.class.getDeclaredField("keyReference");
        reference.setAccessible(true);
        reference.set(cipher, "secret://archive-key");
        tx(em -> {
            em.createNativeQuery("TRUNCATE carabo.tenant CASCADE").executeUpdate();
            em.persist(tenant(BUSINESS, RUC));
            em.persist(tenant("B20999999999", "20999999999"));
            return null;
        });
    }

    @AfterAll
    void releaseDatabase() throws Exception {
        if (database != null) database.close();
        if (container != null) docker("rm", "-f", container);
    }

    @Test
    void concurrentReplayArchivesOnceWithoutCreatingFiscalWork() throws Exception {
        var request = request("external-1", invoice(RUC), null);
        var first = CompletableFuture.supplyAsync(() -> tx(em -> archive(em, BUSINESS, null).archive(request)));
        var second = CompletableFuture.supplyAsync(() -> tx(em -> archive(em, BUSINESS, null).archive(request)));
        var a = first.get(10, TimeUnit.SECONDS);
        var b = second.get(10, TimeUnit.SECONDS);
        assertEquals(a.document().id(), b.document().id());
        assertNotEquals(a.created(), b.created());
        assertEquals("STRUCTURAL_ONLY", a.document().verification());
        assertEquals("PENDING_CDR", a.document().receiptStatus());
        assertEquals(1L, count("external_document_archive"));
        assertEquals(0L, count("document"));
        assertEquals(0L, count("document_sequence"));
        assertEquals(0L, count("async_message_audit"));
        var original = tx(em -> archive(em, BUSINESS, null).original(a.document().id(), false));
        assertArrayEquals(invoice(RUC), original.bytes());
        String encrypted = tx(em -> (String) em.createNativeQuery(
            "SELECT xml_ciphertext FROM carabo.external_document_archive").getSingleResult());
        assertTrue(encrypted.startsWith("v1:"));
        assertFalse(encrypted.contains(request.xml().base64()));
    }

    @Test
    void recordsCdrWithoutOverwritingAndPreservesOriginalZip() throws Exception {
        var withoutCdr = request("external-2", invoice(RUC), null);
        var id = tx(em -> archive(em, BUSINESS, null).archive(withoutCdr)).document().id();
        var absent = assertThrows(RuleViolation.class, () -> tx(em -> archive(em, BUSINESS, null).original(id, true)));
        assertEquals(RuleViolation.Kind.MISSING, absent.kind());
        byte[] zip = zip(cdr("F001-00000042", RUC, "0"));
        var withCdr = request("external-2", invoice(RUC), zip);
        var updated = tx(em -> archive(em, BUSINESS, null).archive(withCdr));
        assertFalse(updated.created());
        assertEquals(id, updated.document().id());
        assertEquals("0", updated.document().cdrCode());
        assertEquals("CDR_PROVIDED", updated.document().receiptStatus());
        assertEquals("operator", updated.document().cdrReceivedBy());
        assertEquals(updated.document(), tx(em -> archive(em, BUSINESS, null).archive(withCdr)).document());
        var downloaded = tx(em -> archive(em, BUSINESS, null).original(id, true));
        assertArrayEquals(zip, downloaded.bytes());
        assertEquals("application/zip", downloaded.mediaType());
        var replacement = request("external-2", invoice(RUC), cdr("F001-42", RUC, "2335"));
        assertViolation(RuleViolation.Kind.CONFLICT, () -> tx(em -> archive(em, BUSINESS, null).archive(replacement)));
    }

    @Test
    void isolatesTenantsAndProducersAndRejectsDuplicateFiscalIdentity() {
        var source = UUID.randomUUID();
        var imported = tx(em -> archive(em, BUSINESS, source).archive(request("external-3", invoice(RUC), null)));
        var id = imported.document().id();
        assertEquals(source.toString(), imported.document().receivedBy());
        assertEquals(id, tx(em -> archive(em, BUSINESS, source).find(id)).id());
        assertViolation(RuleViolation.Kind.MISSING, () -> tx(em -> archive(em, BUSINESS, UUID.randomUUID()).find(id)));
        assertViolation(RuleViolation.Kind.MISSING, () -> tx(em -> archive(em, "B20999999999", null).original(id, false)));
        assertViolation(RuleViolation.Kind.CONFLICT,
            () -> tx(em -> archive(em, BUSINESS, null).archive(request("external-4", invoice(RUC), null))));
        assertViolation(RuleViolation.Kind.CONFLICT, () -> tx(em -> archive(em, BUSINESS, source).archive(
            request("external-3", text(invoice(RUC)).replace("F001-42", "F001-43").getBytes(StandardCharsets.UTF_8), null))));
    }

    @Test
    void rejectsMismatchedIntentEnvironmentAndEvidenceBeforeStorage() {
        var valid = request("external-5", invoice(RUC), null);
        var requests = java.util.List.of(
            new ExternalDocumentArchive.ImportRequest("TO_ISSUE", "BETA", "original-erp", "external-5", valid.xml(), null),
            new ExternalDocumentArchive.ImportRequest("ALREADY_ISSUED", "PRODUCTION", "original-erp", "external-5", valid.xml(), null),
            new ExternalDocumentArchive.ImportRequest("ALREADY_ISSUED", "BETA", "original-erp", "external-5",
                new ExternalFiscalArtifacts.Artifact(valid.xml().base64(), "0".repeat(64)), null),
            request("external-5", invoice("20999999999"), null),
            request("external-5", invoice(RUC), cdr("F001-43", RUC, "0")),
            request("external-5", invoice(RUC), cdr("F001-42", "20999999999", "0"))
        );
        for (var request : requests) {
            assertViolation(RuleViolation.Kind.INVALID, () -> tx(em -> archive(em, BUSINESS, null).archive(request)));
        }
        assertEquals(0L, count("external_document_archive"));
    }

    private ExternalDocumentArchive archive(EntityManager em, String business, UUID producerId) {
        var tenant = em.createQuery("SELECT t FROM Tenant t WHERE t.businessCode = :code", Tenant.class)
            .setParameter("code", business).getSingleResult();
        var archive = new ExternalDocumentArchive();
        archive.em = em;
        archive.cipher = cipher;
        archive.caller = new TenantContext();
        archive.keys = new IdempotencyService();
        archive.keys.em = em;
        if (producerId == null) {
            archive.caller.authenticateUser(tenant, "operator", Set.of("ADMIN_Carabo"), true);
        } else {
            var scopes = Set.of("DOCUMENT_IMPORT", "DOCUMENT_READ");
            var producer = new Producer(producerId, new BusinessScope(business), "original-erp", "ERP", null,
                "test", scopes, "ACTIVE", Instant.now(), Instant.now(), null, null, null, null, 0, 0);
            archive.caller.authenticateProducer(tenant, producer, scopes);
        }
        return archive;
    }

    private <T> T tx(Function<EntityManager, T> operation) {
        try (var em = database.createEntityManager()) {
            var transaction = em.getTransaction();
            transaction.begin();
            try {
                T result = operation.apply(em);
                transaction.commit();
                return result;
            } catch (RuntimeException error) {
                transaction.rollback();
                throw error;
            }
        }
    }

    private long count(String table) {
        return tx(em -> ((Number) em.createNativeQuery("SELECT count(*) FROM carabo." + table).getSingleResult()).longValue());
    }

    private void assertViolation(RuleViolation.Kind kind, Runnable action) {
        assertEquals(kind, assertThrows(RuleViolation.class, action::run).kind());
    }

    private Tenant tenant(String business, String ruc) {
        var tenant = new Tenant();
        tenant.setBusinessCode(business);
        tenant.setIssuerRuc(ruc);
        tenant.setIssuerName("Emisor de prueba");
        tenant.setEnvironment("BETA");
        return tenant;
    }

    private ExternalDocumentArchive.ImportRequest request(String id, byte[] xml, byte[] cdr) {
        return new ExternalDocumentArchive.ImportRequest("ALREADY_ISSUED", "BETA", "original-erp", id,
            artifact(xml), cdr == null ? null : artifact(cdr));
    }

    private ExternalFiscalArtifacts.Artifact artifact(byte[] bytes) {
        return new ExternalFiscalArtifacts.Artifact(Base64.getEncoder().encodeToString(bytes),
            ExternalFiscalArtifacts.sha256(bytes));
    }

    private byte[] invoice(String issuer) {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2"
                xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2">
              <cbc:ID>F001-42</cbc:ID><cbc:IssueDate>2026-11-12</cbc:IssueDate>
              <cbc:InvoiceTypeCode>01</cbc:InvoiceTypeCode><cbc:DocumentCurrencyCode>PEN</cbc:DocumentCurrencyCode>
              <cac:AccountingSupplierParty><cac:Party><cac:PartyIdentification>
                <cbc:ID schemeID="6">%s</cbc:ID>
              </cac:PartyIdentification></cac:Party></cac:AccountingSupplierParty>
              <cac:LegalMonetaryTotal><cbc:PayableAmount currencyID="PEN">118.20</cbc:PayableAmount></cac:LegalMonetaryTotal>
            </Invoice>
            """.formatted(issuer).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] cdr(String document, String issuer, String responseCode) {
        return """
            <ApplicationResponse xmlns="urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2"
                xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2"
                xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2">
              <cac:ReceiverParty><cac:PartyIdentification><cbc:ID>%s</cbc:ID></cac:PartyIdentification></cac:ReceiverParty>
              <cac:DocumentResponse>
                <cac:Response><cbc:ReferenceID>%s</cbc:ReferenceID><cbc:ResponseCode>%s</cbc:ResponseCode></cac:Response>
                <cac:RecipientParty><cac:PartyIdentification><cbc:ID>6-20999999999</cbc:ID></cac:PartyIdentification></cac:RecipientParty>
              </cac:DocumentResponse>
            </ApplicationResponse>
            """.formatted(issuer, document, responseCode).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] zip(byte[] bytes) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("reply/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("reply/R-original.xml"));
            zip.write(bytes);
        }
        return output.toByteArray();
    }

    private String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private String docker(String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("docker");
        command.addAll(java.util.List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(25, TimeUnit.SECONDS));
        var output = text(process.getInputStream().readAllBytes());
        assertEquals(0, process.exitValue(), output);
        return output;
    }
}
