package io.carabo.app.service;

import io.carabo.domain.RuleViolation;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

public final class ExternalFiscalArtifacts {
    private static final int MAX_ARTIFACT_BYTES = 1_048_576;
    private static final String UBL = "urn:oasis:names:specification:ubl:schema:xsd:";
    private static final String CBC = UBL + "CommonBasicComponents-2";
    private static final String CAC = UBL + "CommonAggregateComponents-2";
    private static final String XML = "application/xml";
    private static final String ZIP = "application/zip";

    public record Artifact(String base64, String sha256) {}
    record Identity(String issuer, String type, String series, int number, LocalDate date,
                    String currency, BigDecimal amount) {}
    record Receipt(String code, String mediaType) {}

    static byte[] checkedBytes(Artifact artifact, String label) {
        if (artifact == null || artifact.base64() == null || artifact.sha256() == null
            || !artifact.sha256().matches("[0-9a-f]{64}")
            || artifact.base64().length() > ((MAX_ARTIFACT_BYTES + 2) / 3) * 4) {
            throw invalid(label + " requiere Base64 y SHA-256 en minúsculas (máximo 1 MiB)");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(artifact.base64());
        } catch (IllegalArgumentException error) {
            throw invalid(label + " no tiene Base64 válido");
        }
        if (bytes.length == 0 || bytes.length > MAX_ARTIFACT_BYTES || !sha256(bytes).equals(artifact.sha256())) {
            throw invalid(label + " está vacío, excede 1 MiB o su SHA-256 no coincide");
        }
        return bytes;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static Identity identity(byte[] bytes) {
        Element root = parse(bytes);
        String name = root.getLocalName();
        requireRoot(root, name);
        String type = switch (name) {
            case "Invoice" -> value(root, CBC, "InvoiceTypeCode");
            case "CreditNote" -> "07";
            case "DebitNote" -> "08";
            default -> throw invalid("Tipo UBL no admitido para custodia");
        };
        if (!type.matches(name.equals("Invoice") ? "01|03" : "07|08")) {
            throw invalid("Tipo de comprobante no admitido");
        }
        String[] id = value(root, CBC, "ID").split("-", -1);
        if (id.length != 2 || !id[0].matches("[FB][A-Z0-9]{3}") || !id[1].matches("[0-9]{1,8}")
            || Integer.parseInt(id[1]) == 0
            || (type.equals("01") && !id[0].startsWith("F"))
            || (type.equals("03") && !id[0].startsWith("B"))) {
            throw invalid("Serie o número fiscal inválido");
        }
        Element supplier = child(root, CAC, "AccountingSupplierParty");
        String issuer = partyId(supplier, "CustomerAssignedAccountID");
        if (!issuer.matches("[0-9]{11}")) throw invalid("RUC del emisor inválido");
        String currency = value(root, CBC, "DocumentCurrencyCode");
        Element payable = child(child(root, CAC, name.equals("DebitNote")
            ? "RequestedMonetaryTotal" : "LegalMonetaryTotal"), CBC, "PayableAmount");
        String amount = scalar(payable);
        if (!currency.matches("[A-Z]{3}") || !currency.equals(payable.getAttribute("currencyID"))
            || !amount.matches("[0-9]{1,18}(\\.[0-9]{1,10})?")) {
            throw invalid("Moneda o importe fiscal inválido");
        }
        try {
            return new Identity(issuer, type, id[0], Integer.parseInt(id[1]),
                LocalDate.parse(value(root, CBC, "IssueDate")), currency, new BigDecimal(amount));
        } catch (DateTimeParseException error) {
            throw invalid("Fecha de emisión inválida");
        }
    }

    static Receipt receipt(byte[] bytes, Identity document) {
        boolean zipped = bytes.length >= 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
        Element root = parse(zipped ? unzip(bytes) : bytes);
        requireRoot(root, "ApplicationResponse");
        Element documentResponse = child(root, CAC, "DocumentResponse");
        Element response = child(documentResponse, CAC, "Response");
        Element reference = child(documentResponse, CAC, "DocumentReference");
        String documentId = value(reference, CBC, "ID");
        String responseId = value(response, CBC, "ReferenceID");
        if ((!documentId.isEmpty() && !sameNumber(documentId, document))
            || (!responseId.isEmpty() && !sameNumber(responseId, document))
            || (documentId.isEmpty() && responseId.isEmpty())) {
            throw invalid("El CDR debe identificar la misma serie y número del XML");
        }
        String documentType = value(reference, CBC, "DocumentTypeCode");
        String receiver = partyId(child(root, CAC, "ReceiverParty"), "CustomerAssignedAccountID");
        if ((!documentType.isEmpty() && !document.type().equals(documentType))
            || !document.issuer().equals(receiver)) {
            throw invalid("La identidad fiscal reportada en el CDR difiere del XML");
        }
        String code = value(response, CBC, "ResponseCode");
        if (!code.matches("[0-9]{1,8}")) throw invalid("El CDR requiere un código de respuesta");
        return new Receipt(code, zipped ? ZIP : XML);
    }

    private static boolean sameNumber(String reference, Identity document) {
        String prefix = document.series() + "-";
        return reference.startsWith(prefix) && reference.substring(prefix.length()).matches("[0-9]{1,8}")
            && Integer.parseInt(reference.substring(prefix.length())) == document.number();
    }

    private static String partyId(Element aggregate, String legacyName) {
        Element party = child(aggregate, CAC, "Party");
        if (party == null) party = aggregate;
        String modern = value(child(party, CAC, "PartyIdentification"), CBC, "ID");
        String legacy = value(aggregate, CBC, legacyName);
        if (!modern.isEmpty() && !legacy.isEmpty() && !modern.equals(legacy)) throw invalid("RUC ambiguo");
        return modern.isEmpty() ? legacy : modern;
    }

    private static Element child(Element parent, String ns, String name) {
        if (parent == null) return null;
        Element found = null;
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && ns.equals(element.getNamespaceURI())
                && name.equals(element.getLocalName())) {
                if (found != null) throw invalid("El XML repite el campo " + name);
                found = element;
            }
        }
        return found;
    }

    private static String value(Element parent, String ns, String name) {
        return scalar(child(parent, ns, name));
    }

    private static String scalar(Element element) {
        if (element == null) return "";
        if (element.getElementsByTagName("*").getLength() > 0) throw invalid("Valor XML inválido");
        return element.getTextContent().strip();
    }

    private static void requireRoot(Element root, String name) {
        if (!name.equals(root.getLocalName()) || !(UBL + name + "-2").equals(root.getNamespaceURI())) {
            throw invalid("El XML requiere la raíz UBL " + name);
        }
    }

    private static Element parse(byte[] bytes) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", 64);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        } catch (ParserConfigurationException error) {
            throw new IllegalStateException("El parser XML seguro no está disponible", error);
        } catch (IOException | SAXException error) {
            throw invalid("XML inválido o fuera de los límites del archivo");
        }
    }

    private static byte[] unzip(byte[] bytes) {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] xml = null;
            int entries = 0;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++entries > 16) throw invalid("Demasiadas entradas en el ZIP del CDR");
                if (entry.isDirectory()) {
                    if (zip.read() != -1) throw invalid("Directorio ZIP del CDR inválido");
                    continue;
                }
                if (xml != null || !entry.getName().matches("(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+\\.xml")) {
                    throw invalid("El ZIP del CDR debe contener un solo XML");
                }
                xml = zip.readNBytes(MAX_ARTIFACT_BYTES + 1);
                if (xml.length == 0 || xml.length > MAX_ARTIFACT_BYTES) {
                    throw invalid("El XML del CDR está vacío o excede 1 MiB");
                }
            }
            if (xml == null) throw invalid("El ZIP del CDR debe contener un XML");
            return xml;
        } catch (IOException error) {
            throw invalid("ZIP del CDR inválido");
        }
    }

    static RuleViolation invalid(String message) {
        return new RuleViolation("INVALID_EXTERNAL_DOCUMENT", message, RuleViolation.Kind.INVALID);
    }

    private ExternalFiscalArtifacts() {}
}
