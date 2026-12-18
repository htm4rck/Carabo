package io.carabo.app.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.carabo.domain.RuleViolation;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IntegrationBatchPreviewTest {
    private final IntegrationBatchPreview preview = new IntegrationBatchPreview();
    private final LocalDate today = LocalDate.of(2026, 12, 15);

    IntegrationBatchPreviewTest() {
        preview.mapper = new ObjectMapper();
        preview.validator = new IntegrationPayloadValidator();
    }

    @Test
    void reportsEachDuplicateAndInvalidRowAndRecomputesOnCorrection() {
        String first = invoice("erp-1", 42);
        String second = invoice("erp-1", 43);
        String third = invoice("erp-3", 43);
        var result = report(manifest(first + "," + second + "," + third + ",{}"));
        assertFalse(result.valid());
        assertEquals(0, result.validRows());
        assertEquals(4, result.rows().size());
        assertIssue(result.rows().get(0), "DUPLICATE_EXTERNAL_ID");
        assertIssue(result.rows().get(1), "DUPLICATE_EXTERNAL_ID");
        assertIssue(result.rows().get(1), "DUPLICATE_FISCAL_NUMBER");
        assertIssue(result.rows().get(2), "DUPLICATE_FISCAL_NUMBER");
        assertIssue(result.rows().get(3), "INVALID_FISCAL_NUMBER");
        var corrected = report(manifest(first + "," + invoice("erp-2", 43)));
        assertTrue(corrected.valid());
        assertEquals(2, corrected.validRows());
        assertEquals(2, corrected.rows().get(1).row());
        assertEquals("B20123456789", corrected.businessCode());
        assertNotEquals(result.sha256(), corrected.sha256());
    }

    @Test
    void bindsTheReportToExactBytesAndRequiresExplicitIntentAndEnvironment() {
        String file = manifest(invoice("erp-1", 42));
        assertEquals(report(file), report(file));
        assertNotEquals(report(file).sha256(), report(file + " ").sha256());
        assertThrows(RuleViolation.class, () -> generate(file, "0".repeat(64)));
        assertThrows(RuleViolation.class, () -> report(file.replace("TO_ISSUE", "ALREADY_ISSUED")));
        assertThrows(RuleViolation.class, () -> report(file.replace("BETA", "PRODUCTION")));
        assertThrows(RuleViolation.class, () -> report(file.replace("\"TO_ISSUE\"", "\"TO_ISSUE\", \"intent\":\"TO_ISSUE\"")));
        assertThrows(RuleViolation.class, () -> report(file + "{}"));
        assertThrows(RuleViolation.class, () -> report(manifest("")));
    }

    private void assertIssue(IntegrationBatchPreview.Row row, String code) {
        assertFalse(row.valid());
        assertTrue(row.issues().stream().anyMatch(issue -> code.equals(issue.code())));
    }

    private IntegrationBatchPreview.Preview report(String file) {
        return generate(file, ExternalFiscalArtifacts.sha256(file.getBytes(StandardCharsets.UTF_8)));
    }

    private IntegrationBatchPreview.Preview generate(String file, String hash) {
        return preview.preview(file.getBytes(StandardCharsets.UTF_8), hash, "B20123456789", "BETA", today);
    }

    private String manifest(String documents) {
        return """
            {"format":"CARABO_DOCUMENTOS_V1","intent":"TO_ISSUE","environment":"BETA",
             "cutoffAt":"2026-12-15T12:00:00Z","documents":[%s]}
            """.formatted(documents);
    }

    private String invoice(String id, int number) {
        return """
            {"docType":"01","series":"F001","number":%d,"issueDate":"2026-12-15","currency":"PEN",
             "externalId":"%s","receiver":{"docType":"6","doc":"20131312955","name":"Cliente de prueba"},
             "lines":[{"productCode":"P1","productName":"Servicio","unitCode":"NIU","quantity":1,
                       "unitPrice":100.00,"affectationCode":"10"}]}
            """.formatted(number, id);
    }
}
