package io.carabo.app.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.carabo.domain.RuleViolation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ApplicationScoped
public class IntegrationBatchPreview {
    static final String FORMAT = "CARABO_DOCUMENTOS_V1";
    static final String INTENT = "TO_ISSUE";
    private static final Set<String> MANIFEST_FIELDS = Set.of("format", "intent", "environment", "cutoffAt", "documents");
    private static final int MAX_BATCH_BYTES = 1_048_576;
    private static final int MAX_ROWS = 100;

    @Inject ObjectMapper mapper;
    @Inject IntegrationPayloadValidator validator;

    public record Issue(String path, String code, String severity, String message) {}
    public record Row(int row, String externalId, boolean valid, List<Issue> issues) {}
    public record Preview(String format, String intent, String businessCode, String environment, Instant cutoffAt,
                          String sha256, int validRows, boolean valid, List<Row> rows) {}
    record Inspected(Preview report, JsonNode documents) {}

    public Preview preview(byte[] bytes, String expectedHash, String businessCode, String environment, LocalDate fiscalToday) {
        return inspect(bytes, checkedHash(bytes, expectedHash), businessCode, environment, fiscalToday).report();
    }

    String checkedHash(byte[] bytes, String expectedHash) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BATCH_BYTES) {
            throw invalid("El archivo debe ser JSON de hasta 1 MiB");
        }
        String hash = ExternalFiscalArtifacts.sha256(bytes);
        if (!hash.equals(expectedHash)) throw invalid("X-File-SHA256 debe coincidir con el SHA-256 del archivo");
        return hash;
    }

    Inspected inspect(byte[] bytes, String hash, String businessCode, String environment, LocalDate fiscalToday) {
        JsonNode manifest;
        try {
            manifest = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(bytes);
        } catch (IOException error) {
            throw invalid("El archivo JSON es inválido o contiene campos duplicados");
        }
        if (manifest == null || !manifest.isObject() || !FORMAT.equals(text(manifest, "format"))
            || !INTENT.equals(text(manifest, "intent")) || !environment.equals(text(manifest, "environment"))) {
            throw invalid("El lote requiere CARABO_DOCUMENTOS_V1, intención TO_ISSUE y ambiente de la empresa activa");
        }
        if (!MANIFEST_FIELDS.containsAll(manifest.properties().stream().map(Map.Entry::getKey).toList())) {
            throw invalid("El manifiesto contiene campos ajenos a CARABO_DOCUMENTOS_V1");
        }
        Instant cutoff;
        try {
            cutoff = Instant.parse(text(manifest, "cutoffAt")).truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeParseException error) {
            throw invalid("cutoffAt requiere fecha y hora ISO 8601 con zona");
        }
        JsonNode documents = manifest.path("documents");
        if (!documents.isArray() || documents.isEmpty() || documents.size() > MAX_ROWS) {
            throw invalid("El manifiesto requiere entre 1 y " + MAX_ROWS + " documentos");
        }

        Map<String, Integer> references = new HashMap<>();
        Map<String, Integer> numbers = new HashMap<>();
        Map<String, Integer> sourceDocuments = new HashMap<>();
        for (JsonNode document : documents) {
            references.merge(text(document, "externalId"), 1, Integer::sum);
            numbers.merge(numberKey(document), 1, Integer::sum);
            sourceDocuments.merge(text(document, "sourceDocId"), 1, Integer::sum);
        }
        List<Row> rows = new ArrayList<>(documents.size());
        for (int index = 0; index < documents.size(); index++) {
            JsonNode document = documents.get(index);
            String reference = text(document, "externalId");
            String number = numberKey(document);
            String source = text(document, "sourceDocId");
            var issues = new ArrayList<Issue>();
            var lines = document.path("lines");
            boolean advance = "0104".equals(text(document, "operationType"));
            boolean gift = false;
            for (int line = 0; lines.isArray() && line < lines.size(); line++) {
                String path = "$.lines[" + line + "].";
                var item = lines.get(line);
                boolean free = "35".equals(text(item, "affectationCode"));
                gift |= free;
                if (advance && !"10".equals(item.path("affectationCode").asText("10"))) {
                    issues.add(new Issue(path + "affectationCode", "ADVANCE_TAX", "ERROR", "El anticipo requiere afectación 10"));
                }
                if (!free && item.path("quantity").isNumber() && item.path("unitPrice").isNumber()
                    && item.path("quantity").decimalValue().multiply(item.path("unitPrice").decimalValue())
                        .compareTo(item.path("discount").decimalValue()) <= 0) {
                    issues.add(new Issue(path + "discount", "INVALID_DISCOUNT", "ERROR", "Una venta requiere importe positivo"));
                }
                checkDecimal(item, "quantity", 24, 6, path, issues);
                checkDecimal(item, "unitPrice", 24, 10, path, issues);
                checkDecimal(item, "referenceUnitPrice", 18, 6, path, issues);
                checkDecimal(item, "discount", 18, 2, path, issues);
                checkLength(item, "productCode", 100, path, issues);
                checkLength(item, "productName", 500, path, issues);
                checkLength(item, "unitCode", 10, path, issues);
            }
            if ((gift || advance) && (!"BETA".equals(environment) || !"01".equals(text(document, "docType"))
                || !"PEN".equals(text(document, "currency")) || document.hasNonNull("dueDate") || (advance && gift))) {
                issues.add(new Issue("$.operationType", "UNSUPPORTED_PROFILE", "ERROR", "Se requiere factura al contado en PEN, ambiente BETA"));
            }
            if (!issues.isEmpty()) {
                rows.add(new Row(index + 1, reference, false, List.copyOf(issues)));
                continue;
            }
            for (var issue : validator.validate(document, null, fiscalToday).issues()) {
                String severity = issue.code().equals("UNKNOWN_FIELD") ? "ERROR" : issue.severity();
                issues.add(new Issue(issue.path(), issue.code(), severity, issue.message()));
            }
            if (document.isObject()) {
                checkLength(document, "callbackUrl", 500, "$.", issues);
                var receiver = document.path("receiver");
                checkLength(receiver, "name", 300, "$.receiver.", issues);
                checkLength(receiver, "address", 500, "$.receiver.", issues);
                checkLength(receiver, "docType", 2, "$.receiver.", issues);
                checkLength(receiver, "doc", 20, "$.receiver.", issues);
                checkLength(document.path("reference"), "reason", 500, "$.reference.", issues);
                for (String field : List.of("series", "issueDate", "currency")) {
                    if (text(document, field).isEmpty()) issues.add(new Issue("$." + field,
                        "BATCH_FIELD_REQUIRED", "ERROR", "El lote requiere este valor explícito"));
                }
                if (document.hasNonNull("issuer") || document.hasNonNull("sendMode")) {
                    issues.add(new Issue("$", "BATCH_AUTHORITY_FROM_TENANT", "ERROR",
                        "El emisor y el canal se toman de la configuración de la empresa"));
                }
                if (document.hasNonNull("sourceDocId") && (source.isEmpty() || source.length() > 100)) {
                    issues.add(new Issue("$.sourceDocId", "INVALID_SOURCE_DOCUMENT_ID", "ERROR",
                        "sourceDocId debe ser una referencia de 1 a 100 caracteres"));
                }
            }
            if (!reference.isEmpty() && references.get(reference) > 1) {
                issues.add(new Issue("$.externalId", "DUPLICATE_EXTERNAL_ID", "ERROR", "Referencia externa repetida en el archivo"));
            }
            if (!number.isEmpty() && numbers.get(number) > 1) {
                issues.add(new Issue("$.number", "DUPLICATE_FISCAL_NUMBER", "ERROR", "Serie y correlativo repetidos en el archivo"));
            }
            if (!source.isEmpty() && sourceDocuments.get(source) > 1) {
                issues.add(new Issue("$.sourceDocId", "DUPLICATE_SOURCE_DOCUMENT", "ERROR", "Documento de origen repetido en el archivo"));
            }
            rows.add(new Row(index + 1, reference, issues.stream().noneMatch(issue -> "ERROR".equals(issue.severity())),
                List.copyOf(issues)));
        }
        int validRows = (int) rows.stream().filter(Row::valid).count();
        return new Inspected(new Preview(FORMAT, INTENT, businessCode, environment, cutoff, hash, validRows,
            validRows == rows.size(), List.copyOf(rows)), documents);
    }

    private void checkDecimal(JsonNode line, String field, int precision, int scale, String path, List<Issue> issues) {
        JsonNode value = line.path(field);
        if (value.isMissingNode() || value.isNull() || (!value.isNumber() && !field.equals("discount"))) return;
        if (value.isNumber()) {
            var number = value.decimalValue();
            if (number.scale() <= scale && (long) number.precision() - number.scale() <= precision - scale
                && (!field.equals("discount") || number.signum() >= 0)) return;
        }
        issues.add(new Issue(path + field, "BATCH_DECIMAL_RANGE", "ERROR", "El valor excede la precisión o el rango admitidos"));
    }

    private void checkLength(JsonNode item, String field, int limit, String path, List<Issue> issues) {
        JsonNode node = item.path(field);
        if (node.isMissingNode() || node.isNull()) return;
        String value = node.asText();
        if (!node.isTextual() || value.codePointCount(0, value.length()) > limit || value.contains("\u0000")) {
            issues.add(new Issue(path + field, "BATCH_TEXT_RANGE", "ERROR", "El valor debe ser texto de hasta " + limit + " caracteres"));
        }
    }

    private String numberKey(JsonNode document) {
        String series = text(document, "series");
        JsonNode number = document.path("number");
        return !series.isEmpty() && number.isIntegralNumber() ? series + "-" + number.asText() : "";
    }

    private String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isTextual() ? value.asText().strip() : "";
    }

    private RuleViolation invalid(String message) {
        return new RuleViolation("INVALID_DOCUMENT_BATCH", message, RuleViolation.Kind.INVALID);
    }
}
