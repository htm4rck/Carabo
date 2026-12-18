package io.carabo.app.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.carabo.app.security.SecretResolver;
import io.carabo.app.security.TenantContext;
import io.carabo.core.entity.*;
import io.carabo.core.enums.DocumentStatus;
import io.carabo.core.enums.SendMode;
import io.carabo.domain.RuleViolation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.ws.rs.WebApplicationException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocumentBatchIngestionTest {
    private static final String BUSINESS = "B20123456789";
    private static final String RUC = "20123456789";
    private static final String OTHER_BUSINESS = "B20999999999";
    private static final String PASSWORD = "laboratory-only";
    private static final String CDR = "<ApplicationResponse>respuesta local del proveedor de laboratorio</ApplicationResponse>";
    private final FiscalClock clock = new FiscalClock("America/Lima");
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    @TempDir Path files;
    private Path working;
    private String container;
    private EntityManagerFactory database;
    private HttpServer peer;
    private volatile int peerStatus;
    private volatile String peerCdr;
    private volatile String peerCode;
    private final AtomicInteger submissions = new AtomicInteger();

    @BeforeAll void startDatabase() throws Exception {
        var password = UUID.randomUUID().toString();
        container = docker("run", "--rm", "-d", "-e", "POSTGRES_PASSWORD=" + password,
            "-p", "127.0.0.1::5432", "postgres:16-alpine");
        var port = docker("port", container, "5432/tcp").strip().split(":")[1];
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        for (int attempt = 0; ; attempt++) {
            try (var connection = DriverManager.getConnection(url, "postgres", password)) {
                break;
            } catch (java.sql.SQLException retry) {
                if (attempt == 50) throw retry;
                Thread.sleep(100);
            }
        }
        try (var connection = DriverManager.getConnection(url, "postgres", password);
             var statement = connection.createStatement(); var paths = Files.list(Path.of("../../../migrations"))) {
            for (var file : paths.filter(p -> p.toString().endsWith(".sql"))
                .filter(p -> !p.getFileName().toString().startsWith("002-")).sorted().toList()) {
                statement.execute(Files.readString(file));
            }
        }
        database = new Configuration().addAnnotatedClass(Tenant.class).addAnnotatedClass(DocumentIngestionBatch.class)
            .addAnnotatedClass(Document.class).addAnnotatedClass(DocumentLine.class).addAnnotatedClass(DocumentTax.class)
            .addAnnotatedClass(DocumentSendLog.class).addAnnotatedClass(FiscalRouteRevision.class)
            .setProperty("hibernate.connection.url", url).setProperty("hibernate.connection.username", "postgres")
            .setProperty("hibernate.connection.password", password).setProperty("hibernate.connection.pool_size", "6")
            .setProperty("hibernate.hbm2ddl.auto", "validate").buildSessionFactory();
    }

    @BeforeEach void seed() throws Exception {
        working = Files.createTempDirectory(files, "cpe-");
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
            "-genkeypair", "-alias", "laboratory", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=Carabo Lab,C=PE",
            "-storetype", "PKCS12", "-keystore", working.resolve("lab.p12").toString(),
            "-storepass", PASSWORD, "-keypass", PASSWORD, "-validity", "365", "-noprompt")
            .redirectErrorStream(true).start();
        assertEquals(0, keytool.waitFor(), new String(keytool.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        peerCdr = CDR;
        peerCode = "0";
        peerStatus = 200;
        submissions.set(0);
        peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        peer.createContext("/api/v1/documents", exchange -> {
            try (exchange) {
                if ("POST".equals(exchange.getRequestMethod())) submissions.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                String response = peerStatus == 200 ? """
                    {"status":"%s","responseCode":"%s","externalId":"lab-ticket","cdrContent":"%s"}
                    """.formatted(peerCode.equals("0") ? "ACCEPTED" : "REJECTED", peerCode,
                        Base64.getEncoder().encodeToString(peerCdr.getBytes(StandardCharsets.UTF_8)))
                    : "{\"message\":\"Acuse perdido después de registrar el envío\"}";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(peerStatus, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        peer.start();
        tx(em -> {
            em.createNativeQuery("TRUNCATE carabo.document, carabo.tenant CASCADE").executeUpdate();
            em.persist(tenant(BUSINESS, RUC));
            em.persist(tenant(OTHER_BUSINESS, "20999999999"));
            em.flush();
            em.createNativeQuery("INSERT INTO carabo.capture_profile VALUES ('B20123456789',1,'STANDALONE','start','setup')").executeUpdate();
            return null;
        });
    }

    @AfterEach void stopPeer() {
        if (peer != null) peer.stop(0);
    }

    @AfterAll void close() throws Exception {
        if (database != null) database.close();
        if (container != null) docker("stop", container);
    }

    @Test void discoveryAndCommandsRequireCurrentLicenseRoleAndTenantMembership() {
        tx(em -> {
            em.createNativeQuery("""
                CREATE SCHEMA auth;
                CREATE SCHEMA setup;
                CREATE TABLE setup.business("businessCode" text, "businessName" text, status text, deleted_at timestamptz);
                CREATE TABLE auth."user"("userCode" text, "isActive" boolean);
                CREATE TABLE auth.user_business("userCode" text,"businessCode" text,"isActive" boolean);
                CREATE TABLE auth.user_business_role("userCode" text,"businessCode" text,"roleCode" text);
                CREATE TABLE auth.license("userCode" text,"businessCode" text,type text,status text,"isActive" boolean,
                    "expirationDate" date,"deletedAt" timestamptz,"poolId" text);
                CREATE TABLE auth.license_pool(id text,status text,"deletedAt" timestamptz,"poolExpirationDate" date);
                INSERT INTO setup.business VALUES('B20123456789','A','ENABLED',NULL),('B20999999999','B','ENABLED',NULL);
                INSERT INTO auth."user" VALUES('operator',true);
                INSERT INTO auth.user_business VALUES('operator','B20123456789',true);
                INSERT INTO auth.license VALUES('operator','B20123456789','professional','ASSIGNED',true,NULL,NULL,NULL);
                INSERT INTO auth.user_business_role VALUES('operator','B20123456789','OPERATOR_Carabo')
                """).executeUpdate();
            var access = new io.carabo.app.security.HumanAccessService(em);
            assertTrue(access.availableBusinesses("operator", false).getFirst().manualCapture());
            assertFalse(access.resolve("operator", BUSINESS, true).root());
            assertFalse(access.resolve("operator", OTHER_BUSINESS, true).allowed());
            em.createNativeQuery("INSERT INTO carabo.capture_profile VALUES ('B20123456789',2,'INTEGRATED','cut','setup')").executeUpdate();
            assertFalse(access.availableBusinesses("operator", false).getFirst().manualCapture());
            assertTrue(access.resolve("operator", BUSINESS, false).allowed());
            em.createNativeQuery("UPDATE auth.license SET \"expirationDate\"=CURRENT_DATE-1").executeUpdate();
            assertFalse(access.resolve("operator", BUSINESS, true).allowed());
            em.createNativeQuery("UPDATE auth.license SET \"expirationDate\"=NULL; DELETE FROM auth.user_business_role").executeUpdate();
            assertTrue(access.availableBusinesses("operator", true).isEmpty());
            return null;
        });
    }

    @Test void cutoverKeepsReceiptsAndDeniesNewManualEmissionsEvenWithExistingSession() {
        var input = file(invoice("before", 1, "PEN"));
        var before = confirm(input);
        tx(em -> em.createNativeQuery("INSERT INTO carabo.capture_profile VALUES ('B20123456789',2,'SUITE','cut','setup')").executeUpdate());
        assertEquals(before.receipt().batchId(), confirm(input).receipt().batchId());
        assertThrows(jakarta.ws.rs.ForbiddenException.class, () -> confirm(file(invoice("after", 2, "PEN"))));
        for (var code : List.of(BUSINESS, OTHER_BUSINESS)) {
            assertThrows(jakarta.ws.rs.ForbiddenException.class, () -> tx(em -> {
                var request = new io.carabo.core.dto.EmitDocumentRequest();
                request.setBusinessCode(code);
                return service(em).emitManual(request);
            }));
        }
        assertEquals(1L, (long) tx(em -> em.createQuery("SELECT count(d) FROM Document d", Long.class).getSingleResult()));
    }

    @Test void concurrentConfirmationAndReplayPreserveOneBatchAndExactAmounts() throws Exception {
        var input = file(invoice("one", 1, "PEN"), invoice("two", 2, "PEN"), invoice("three", 3, "USD"));
        assertEquals(RuleViolation.Kind.INVALID, assertThrows(RuleViolation.class,
            () -> tx(em -> ingestion(em, BUSINESS).confirm(input, ExternalFiscalArtifacts.sha256(input), null))).kind());
        var first = CompletableFuture.supplyAsync(() -> confirm(input));
        var second = CompletableFuture.supplyAsync(() -> confirm(input));
        var a = first.get(12, TimeUnit.SECONDS);
        var b = second.get(12, TimeUnit.SECONDS);
        assertNotEquals(a.created(), b.created());
        assertEquals(a.receipt(), b.receipt());
        assertEquals(3, a.receipt().rows().size());
        assertTrue(a.receipt().rows().stream().allMatch(row -> "QUEUED".equals(row.status())));
        assertEquals(List.of("236.00", "118.00"), a.receipt().totals().stream().map(DocumentBatchIngestion.Total::total).toList());
        assertEquals(0, submissions.get());
        assertEquals(3, countDocuments());
        assertEquals(RuleViolation.Kind.MISSING, assertThrows(RuleViolation.class,
            () -> tx(em -> ingestion(em, OTHER_BUSINESS).find(a.receipt().batchId()))).kind());
        var conflict = file(invoice("new-row", 4, "PEN"), invoice("one", 5, "PEN"));
        assertEquals(RuleViolation.Kind.CONFLICT, assertThrows(RuleViolation.class, () -> confirm(conflict)).kind());
        assertEquals(3, countDocuments());
    }

    @Test void signedAcceptanceAndRejectionAreRecoverableForOriginalProducer() throws Exception {
        String folder = System.getenv("CARABO_ODOO_TEST_DIR");
        var cases = folder == null ? mapper.readTree("""
            [{"expectedCode":"0","payload":%s},{"expectedCode":"2324","payload":%s}]
            """.formatted(invoice("accepted", 1, "PEN"), invoice("rejected", 2, "PEN")))
            : mapper.readTree(Files.readAllBytes(Path.of(folder, "cases.json"))).required("cases");
        assertEquals(2, cases.size());
        for (int i = 0; i < cases.size(); i++) {
            var payload = cases.get(i).required("payload");
            var input = file(mapper.writeValueAsString(payload));
            var batch = confirm(input).receipt();
            var row = batch.rows().getFirst();
            var id = row.documentId();
            var claim = tx(em -> service(em).claimBatchDocument(id));
            peerCode = cases.get(i).required("expectedCode").asText();
            assertEquals(i == 0 ? "0" : "2324", peerCode);
            peerCdr = """
                <ApplicationResponse xmlns="urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2">
                  <ReceiverParty><ID>20123456789</ID></ReceiverParty>
                  <DocumentResponse><DocumentReference><ID>%s-%08d</ID></DocumentReference>
                    <Response><ResponseCode>%s</ResponseCode><Description>LAB</Description></Response>
                  </DocumentResponse>
                </ApplicationResponse>
                """.formatted(row.series(), row.number(), peerCode);
            var outcome = service(null).transmitBatchDocument(claim);
            tx(em -> { service(em).recordBatchSubmission(claim, outcome); return null; });
            var receipt = confirm(input).receipt();
            assertEquals(i == 0 ? "ACCEPTED" : "REJECTED", receipt.rows().getFirst().status());
            assertEquals(id, receipt.rows().getFirst().documentId());
            var xml = tx(em -> service(em).getSignedXml(id, BUSINESS)).orElseThrow();
            var cdr = tx(em -> service(em).getCdr(id, BUSINESS)).orElseThrow();
            assertEquals(peerCdr, cdr);
            assertEquals(claim.signedXml(), xml);
            if (folder != null) {
                Files.writeString(Path.of(folder, i + ".xml"), xml);
                Files.writeString(Path.of(folder, i + ".cdr"), cdr);
                Files.writeString(Path.of(folder, i + ".json"), mapper.writeValueAsString(receipt));
            }
        }
        assertEquals(2, submissions.get());
    }

    @Test void betaFreeTransferAndAdvancePreserveTheirOwnAmountsAndSignedUbl() throws Exception {
        var free = invoice("free", 1, "PEN").replace("\"unitPrice\":100,\"affectationCode\":\"10\"",
            "\"unitPrice\":0,\"referenceUnitPrice\":1250,\"affectationCode\":\"35\"");
        var advance = invoice("advance", 2, "PEN").replace("\"series\":", "\"operationType\":\"0104\",\"series\":");
        var input = file(free, advance);
        var receipt = confirm(input).receipt();
        for (var row : receipt.rows()) {
            boolean gift = row.number() == 1;
            assertEquals(gift ? "0.00" : "118.00", row.total());
            var claim = tx(em -> service(em).claimBatchDocument(row.documentId()));
            var xml = claim.signedXml();
            assertTrue(io.carabo.signer.XmlSignatureVerifier.verify(xml).valid());
            if (gift) {
                assertTrue(xml.contains("languageLocaleID=\"1002\""));
                assertTrue(xml.contains(">1250.00</cbc:TaxableAmount>"));
                assertTrue(xml.contains(">02</cbc:PriceTypeCode>"));
                assertTrue(xml.contains(">0.00</cbc:PayableAmount>"));
            } else {
                assertTrue(xml.contains("listID=\"0104\""));
                assertTrue(xml.contains(">118.00</cbc:PayableAmount>"));
            }
            peerCode = gift ? "0" : "2324";
            peerCdr = "<CDR><ID>F001-%08d</ID><ResponseCode>%s</ResponseCode></CDR>".formatted(row.number(), peerCode);
            var result = service(null).transmitBatchDocument(claim);
            tx(em -> { service(em).recordBatchSubmission(claim, result); return null; });
            assertEquals(peerCdr, tx(em -> service(em).getCdr(row.documentId(), BUSINESS)).orElseThrow());
        }
        var replay = confirm(input).receipt();
        assertEquals("ACCEPTED", replay.rows().get(0).status());
        assertEquals("REJECTED", replay.rows().get(1).status());
        assertEquals(2, countDocuments());
        assertEquals(2, submissions.get());
    }

    @Test void discountedLinesSurvivePersistenceSignatureAndReceiptByAffectation() throws Exception {
        int number = 0;
        for (var code : List.of("10", "20", "30", "40")) {
            var data = invoice("discount-" + code, ++number, "PEN")
                .replace("\"affectationCode\":\"10\"", "\"affectationCode\":\"" + code + "\",\"discount\":10.00");
            var input = file(data);
            var row = confirm(input).receipt().rows().getFirst();
            var expected = code.equals("10") ? "106.20" : "90.00";
            assertEquals("90.00", row.taxBase());
            assertEquals(expected, row.total());
            var claim = tx(em -> service(em).claimBatchDocument(row.documentId()));
            assertTrue(io.carabo.signer.XmlSignatureVerifier.verify(claim.signedXml()).valid());
            assertTrue(claim.signedXml().contains(">" + expected + "</cbc:PayableAmount>"));
            assertTrue(claim.signedXml().contains(">10.00</cbc:Amount>"));
            peerCode = "0";
            peerCdr = "<CDR><ID>F001-%08d</ID><ResponseCode>0</ResponseCode></CDR>".formatted(row.number());
            var result = service(null).transmitBatchDocument(claim);
            tx(em -> { service(em).recordBatchSubmission(claim, result); return null; });
            var replay = confirm(input).receipt().rows().getFirst();
            assertEquals("ACCEPTED", replay.status());
            assertEquals(expected, replay.total());
            assertEquals(peerCdr, tx(em -> service(em).getCdr(row.documentId(), BUSINESS)).orElseThrow());
        }
        assertEquals(4, submissions.get());
    }

    @Test void disallowsImplicitGiftsAndUnsupportedAdvanceCombinations() {
        var bad = invoice("not-a-gift", 1, "PEN").replace("\"unitPrice\":100", "\"unitPrice\":100,\"discount\":100");
        assertThrows(WebApplicationException.class, () -> confirm(file(bad)));
        var advance = invoice("advance", 2, "USD").replace("\"series\":", "\"operationType\":\"0104\",\"series\":");
        assertThrows(WebApplicationException.class, () -> confirm(file(advance)));
        assertEquals(0, countDocuments());
        assertEquals(0, submissions.get());
    }

    @Test void invalidFileLeavesNoIntentAndCorrectedFileCanBeConfirmed() {
        var invalid = file(invoice("invalid", 1, "PEN"), invoice("duplicate", 1, "PEN"));
        var error = assertThrows(WebApplicationException.class, () -> confirm(invalid));
        assertEquals(422, error.getResponse().getStatus());
        assertEquals(0, countDocuments());
        assertTrue(confirm(file(invoice("invalid", 1, "PEN"), invoice("duplicate", 2, "PEN"))).created());
    }

    @Test void workerClaimsOncePersistsOriginalsAndReportsFiscalResultAfterCommit() throws Exception {
        var input = file(invoice("fiscal", 4, "PEN"));
        var receipt = confirm(input).receipt();
        var id = receipt.rows().getFirst().documentId();
        assertEquals(List.of(id), tx(em -> service(em).findUnsubmittedBatchDocuments()));
        var first = CompletableFuture.supplyAsync(() -> tx(em -> service(em).claimBatchDocument(id)));
        var second = CompletableFuture.supplyAsync(() -> tx(em -> service(em).claimBatchDocument(id)));
        var a = first.get(12, TimeUnit.SECONDS);
        var b = second.get(12, TimeUnit.SECONDS);
        assertNotEquals(a == null, b == null);
        var claim = a != null ? a : b;
        assertTrue(claim.signedXml().contains("SignatureValue"));
        assertEquals("SIGNED", tx(em -> ingestion(em, BUSINESS).find(receipt.batchId())).rows().getFirst().status());
        assertEquals(0, submissions.get());
        var outcome = service(null).transmitBatchDocument(claim);
        tx(em -> { service(em).recordBatchSubmission(claim, outcome); return null; });
        assertEquals(1, submissions.get());
        assertEquals("ACCEPTED", confirm(input).receipt().rows().getFirst().status());
        assertEquals(CDR, tx(em -> service(em).getCdr(id, BUSINESS)).orElseThrow());
        assertEquals(claim.signedXml(), tx(em -> service(em).getSignedXml(id, BUSINESS)).orElseThrow());
    }

    @Test void lostProviderOutcomeIsRecoverableWithoutAutomaticOrManualResubmission() {
        peerStatus = 503;
        var input = file(invoice("uncertain", 8, "PEN"));
        var batch = confirm(input).receipt();
        var id = batch.rows().getFirst().documentId();
        var claim = tx(em -> service(em).claimBatchDocument(id));
        var outcome = service(null).transmitBatchDocument(claim);
        tx(em -> { service(em).recordBatchSubmission(claim, outcome); return null; });
        tx(em -> { assertTrue(service(em).retry(id, BUSINESS)); return null; });
        assertTrue(tx(em -> service(em).findUnsubmittedBatchDocuments()).isEmpty());
        assertTrue(tx(em -> service(em).findRetryable()).isEmpty());
        assertNull(tx(em -> service(em).claimBatchDocument(id)));
        assertTrue(confirm(input).receipt().rows().getFirst().detail().contains("incierto"));
        assertEquals(1, submissions.get());
    }

    @Test void configurationChangeDefersTheSameDocumentUntilItsOriginalEnvironmentReturns() {
        var input = file(invoice("environment", 10, "PEN"));
        var batch = confirm(input).receipt();
        var id = batch.rows().getFirst().documentId();
        changeEnvironment("PRODUCTION");
        assertNull(tx(em -> service(em).claimBatchDocument(id)));
        assertEquals("BLOCKED_CONFIGURATION", tx(em -> ingestion(em, BUSINESS).find(batch.batchId())).rows().getFirst().status());
        changeEnvironment("BETA");
        tx(em -> { service(em).retry(id, BUSINESS); return null; });
        assertNotNull(tx(em -> service(em).claimBatchDocument(id)));
        assertEquals(0, submissions.get());
    }

    private DocumentBatchIngestion.Confirmation confirm(byte[] input) {
        return tx(em -> ingestion(em, BUSINESS).confirm(input, ExternalFiscalArtifacts.sha256(input), "TO_ISSUE"));
    }

    private void changeEnvironment(String env) {
        tx(em -> {
            em.createQuery("FROM Tenant t WHERE t.businessCode = :business", Tenant.class)
                .setParameter("business", BUSINESS).getSingleResult().setEnvironment(env);
            return null;
        });
    }

    private long countDocuments() {
        return tx(em -> em.createQuery("SELECT count(d) FROM Document d", Long.class).getSingleResult());
    }

    private Tenant tenant(String business, String ruc) {
        var tenant = new Tenant();
        tenant.setBusinessCode(business);
        tenant.setIssuerRuc(ruc);
        tenant.setIssuerName("Emisor de laboratorio");
        tenant.setEnvironment("BETA");
        tenant.setSendMode(SendMode.OSE);
        tenant.setOseBaseUrl("http://127.0.0.1:" + peer.getAddress().getPort());
        tenant.setOseApiToken(PASSWORD);
        tenant.setCertificateFile("lab.p12");
        tenant.setCertificatePassword(PASSWORD);
        tenant.setCertificateAlias("laboratory");
        return tenant;
    }

    private FiscalReconciliation reconciliation(EntityManager em,String company) {
        var service=new FiscalReconciliation();
        service.em=em;
        service.clock=clock;
        service.caller=new TenantContext();
        service.caller.authenticateUser(tenant(company,RUC),"reviewer",Set.of("SUPERVISOR_Carabo"),false);
        return service;
    }

    @Test void signedRetentionNeedsIndependentFinanceAndSalesBookReconcilesOnce() throws Exception {
        var row=confirm(file(invoice("withholding",1,"PEN").replace("\"unitPrice\":100", "\"unitPrice\":1000"))).receipt().rows().getFirst();
        var id=row.documentId();
        var claim=tx(em->service(em).claimBatchDocument(id));
        peerCode="0";peerCdr="<CDR><ResponseCode>0</ResponseCode></CDR>";
        var outcome=service(null).transmitBatchDocument(claim);
        tx(em->{service(em).recordBatchSubmission(claim,outcome);return null;});
        String month=java.time.YearMonth.from(clock.today()).toString();
        String source="""
            <Retention xmlns="urn:sunat:names:specification:ubl:peru:schema:xsd:Retention-1"
              xmlns:ext="urn:oasis:names:specification:ubl:schema:xsd:CommonExtensionComponents-2"
              xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
              xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2"
              xmlns:sac="urn:sunat:names:specification:ubl:peru:schema:xsd:SunatAggregateComponents-1">
              <ext:UBLExtensions><ext:UBLExtension><ext:ExtensionContent/></ext:UBLExtension></ext:UBLExtensions>
              <cbc:ID>R001-00000003</cbc:ID><cbc:IssueDate>DATE</cbc:IssueDate>
              <cac:AgentParty><cac:PartyIdentification><cbc:ID schemeID="6">20131312955</cbc:ID></cac:PartyIdentification></cac:AgentParty>
              <cac:ReceiverParty><cac:PartyIdentification><cbc:ID schemeID="6">20123456789</cbc:ID></cac:PartyIdentification></cac:ReceiverParty>
              <sac:SUNATRetentionSystemCode>01</sac:SUNATRetentionSystemCode><sac:SUNATRetentionPercent>3</sac:SUNATRetentionPercent>
              <cbc:TotalInvoiceAmount currencyID="PEN">15.00</cbc:TotalInvoiceAmount><sac:SUNATTotalPaid currencyID="PEN">485.00</sac:SUNATTotalPaid>
              <sac:SUNATRetentionDocumentReference><cbc:ID schemeID="01">F001-00000001</cbc:ID>
                <cbc:IssueDate>DATE</cbc:IssueDate><cbc:TotalInvoiceAmount currencyID="PEN">1180.00</cbc:TotalInvoiceAmount>
                <cac:Payment><cbc:PaidAmount currencyID="PEN">500.00</cbc:PaidAmount><cbc:PaidDate>DATE</cbc:PaidDate></cac:Payment>
                <sac:SUNATRetentionInformation><sac:SUNATRetentionAmount currencyID="PEN">15.00</sac:SUNATRetentionAmount>
                <sac:SUNATRetentionDate>DATE</sac:SUNATRetentionDate><sac:SUNATNetTotalPaid currencyID="PEN">485.00</sac:SUNATNetTotalPaid>
                </sac:SUNATRetentionInformation>
              </sac:SUNATRetentionDocumentReference>
            </Retention>
            """.replace("DATE",clock.today().toString());
        String signed;
        try(var input=Files.newInputStream(working.resolve("lab.p12"))) {
            signed=new io.carabo.signer.XmlSigner(input,PASSWORD).sign(source).signedXml();
        }
        final byte[] bytes=signed.getBytes(StandardCharsets.UTF_8);
        var fingerprint=ExternalFiscalArtifacts.sha256(io.carabo.signer.XmlSignatureVerifier.verify(signed).certificate().getEncoded());
        assertThrows(WebApplicationException.class,()->tx(em->reconciliation(em,BUSINESS).retention(id,"payment-1",bytes)));
        tx(em->{
            em.createNativeQuery("INSERT INTO carabo.retention_contract VALUES (:bc,1,'20131312955',:day,:day,'contract-1',:fp,true)")
                .setParameter("bc",BUSINESS).setParameter("day",clock.today()).setParameter("fp",fingerprint).executeUpdate();
            em.createNativeQuery("INSERT INTO carabo.retention_payment VALUES (:bc,1,:id,'payment-1',:day,500,15,'finance-1',:hash)")
                .setParameter("bc",BUSINESS).setParameter("id",id).setParameter("day",clock.today())
                .setParameter("hash",ExternalFiscalArtifacts.sha256(bytes)).executeUpdate();
            return null;
        });
        assertThrows(WebApplicationException.class,()->tx(em->reconciliation(em,OTHER_BUSINESS).retention(id,"payment-1",bytes)));
        assertThrows(WebApplicationException.class,()->tx(em->reconciliation(em,BUSINESS).retention(id,"payment-1",source.getBytes(StandardCharsets.UTF_8))));
        tx(em->{em.createNativeQuery("UPDATE carabo.retention_contract SET enabled=false").executeUpdate();return null;});
        assertThrows(WebApplicationException.class,()->tx(em->reconciliation(em,BUSINESS).retention(id,"payment-1",bytes)));
        tx(em->{em.createNativeQuery("UPDATE carabo.retention_contract SET enabled=true").executeUpdate();return null;});
        var a=CompletableFuture.supplyAsync(()->tx(em->reconciliation(em,BUSINESS).retention(id,"payment-1",bytes)));
        var b=CompletableFuture.supplyAsync(()->tx(em->reconciliation(em,BUSINESS).retention(id,"payment-1",bytes)));
        assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        String book=tx(em->reconciliation(em,BUSINESS).book(month));
        assertEquals(book,tx(em->reconciliation(em,BUSINESS).book(month)));
        var parsed=mapper.readTree(book);
        assertEquals(1180,parsed.required("balances").get(0).required("amount").asInt());
        var retained=parsed.required("rows").get(0).required("retentions");
        assertEquals(1,retained.size());
        assertEquals(485,retained.get(0).required("net").asInt());
        tx(em->{
            em.createNativeQuery("""
             INSERT INTO carabo.document(business_code,doc_type,series,number,issue_date,issuer_ruc,issuer_name,
                receiver_doc_type,receiver_doc,receiver_name,tax_base,igv_amount,total,currency,status,ref_series,ref_number,ref_doc_type)
             SELECT business_code,v.kind,v.serie,77,issue_date,issuer_ruc,issuer_name,receiver_doc_type,receiver_doc,receiver_name,
                100,18,118,currency,v.state,series,number,'01' FROM carabo.document CROSS JOIN
                (VALUES ('CREDIT_NOTE','FC01','OBSERVED'),('DEBIT_NOTE','FD01','PENDING'),
                ('DEBIT_NOTE','FD02','REJECTED')) v(kind,serie,state) WHERE id=:id
             """).setParameter("id",id).executeUpdate();
            return null;
        });
        var summary=mapper.readTree(tx(em->reconciliation(em,BUSINESS).book(month)).toString()).required("balances").get(0);
        assertEquals(1062,summary.required("amount").asInt());
        assertEquals(162,summary.required("igv").asInt());
        assertEquals(2,summary.required("excluded").asInt());
        String other=tx(em->reconciliation(em,OTHER_BUSINESS).book(month));
        assertTrue(mapper.readTree(other).required("rows").isEmpty());
        assertThrows(WebApplicationException.class,()->tx(em->reconciliation(em,BUSINESS).book("2026-13")));
    }

    private DocumentService service(EntityManager em) {
        var service = new DocumentService();
        service.em = em;
        service.fiscalClock = clock;
        service.storagePath = working.resolve("documents").toString();
        service.storageEncryptionKey = Optional.empty();
        service.certsBasePath = working.toString();
        service.secretResolver = new SecretResolver();
        service.metrics = new OperationalMetrics();
        service.metrics.registry = new SimpleMeterRegistry();
        service.tenantService = new TenantService();
        service.tenantService.em = em;
        service.fiscalRouting = new FiscalRoutingService();
        service.fiscalRouting.em = em;
        service.fiscalRouting.json = mapper;
        service.notificationService = new NotificationService() {
            @Override public void enqueueFor(Document doc, Tenant tenant) {}
        };
        return service;
    }

    private DocumentBatchIngestion ingestion(EntityManager em, String business) {
        var service = new DocumentBatchIngestion();
        service.em = em;
        service.mapper = mapper;
        service.clock = clock;
        service.keys = new IdempotencyService();
        service.keys.em = em;
        service.documents = service(em);
        service.preview = new IntegrationBatchPreview();
        service.preview.mapper = mapper;
        service.preview.validator = new IntegrationPayloadValidator();
        service.caller = new TenantContext();
        service.caller.authenticateUser(em.createQuery("FROM Tenant t WHERE t.businessCode = :business", Tenant.class)
            .setParameter("business", business).getSingleResult(), "laboratory-operator", Set.of("SUPERVISOR_Carabo"), false);
        return service;
    }

    private byte[] file(String... rows) {
        return """
            {"format":"CARABO_DOCUMENTOS_V1","intent":"TO_ISSUE","environment":"BETA",
             "cutoffAt":"2026-12-15T00:00:00Z","documents":[%s]}
            """.formatted(String.join(",", rows)).getBytes(StandardCharsets.UTF_8);
    }

    private String invoice(String reference, int number, String currency) {
        return """
            {"docType":"01","series":"F001","number":%d,"externalId":"%s","currency":"%s","issueDate":"%s",
             "receiver":{"docType":"6","doc":"20131312955","name":"Receptor de laboratorio"},
             "lines":[{"productCode":"SERV","productName":"Servicio de laboratorio","unitCode":"NIU",
                       "quantity":1,"unitPrice":100,"affectationCode":"10"}]}
            """.formatted(number, reference, currency, clock.today());
    }

    private <T> T tx(Function<EntityManager, T> operation) {
        try (var em = database.createEntityManager()) {
            var tx = em.getTransaction();
            tx.begin();
            try {
                T result = operation.apply(em);
                tx.commit();
                return result;
            } catch (RuntimeException error) {
                if (tx.isActive()) tx.rollback();
                throw error;
            }
        }
    }

    private String docker(String... args) throws Exception {
        var command = new ArrayList<String>();
        command.add("docker");
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(25, TimeUnit.SECONDS));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        return output.strip();
    }
}
