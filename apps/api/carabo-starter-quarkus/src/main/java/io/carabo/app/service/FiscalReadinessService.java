package io.carabo.app.service;

import io.carabo.app.security.SecretResolver;
import io.carabo.core.entity.Tenant;
import io.carabo.core.enums.SendMode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Builds a safe, non-secret preflight for direct SUNAT emission. */
@ApplicationScoped
public class FiscalReadinessService {

    @Inject
    SecretResolver secretResolver;

    @Inject
    FiscalClock fiscalClock;

    @ConfigProperty(name = "carabo.certs.base-path", defaultValue = "/app/certs")
    String certsBasePath;

    @ConfigProperty(name = "carabo.certs.trust-anchors")
    java.util.Optional<String> trustAnchors = java.util.Optional.empty();

    public FiscalReadiness assess(Tenant tenant) {
        List<ReadinessCheck> checks = new ArrayList<>();
        checks.add(check("tenant-active", "Empresa activa", tenant.isActive(), true,
            "Activa la empresa antes de emitir."));
        boolean ose = tenant.getSendMode() == SendMode.OSE;
        checks.add(check("send-mode", "Canal de envío", tenant.getSendMode() != null, true,
            "Selecciona SUNAT directo u OSE como canal de envío."));
        checks.add(check("issuer", "Identidad fiscal", present(tenant.getIssuerRuc())
                && tenant.getIssuerRuc().matches("\\d{11}") && present(tenant.getIssuerName()), true,
            "Completa RUC y razón social del emisor."));
        checks.add(check("series", "Series documentales", present(tenant.getInvoiceSeries())
                && present(tenant.getReceiptSeries()), true,
            "Configura las series de factura y boleta."));
        checks.add(check("api-key", "Clave de integración", present(tenant.getApiKeyHash()), true,
            "Rota la API key y consérvala en el secret store del productor."));
        checks.add(check("sol-user", "Usuario SOL", present(tenant.getSolUser()), !ose,
            "Configura el usuario SOL del emisor."));
        checks.add(check("sol-password", "Contraseña SOL", resolves(tenant.getSolPassword()), !ose,
            "Guarda la contraseña en el secret store y configura su referencia secret://."));
        if (ose) {
            checks.add(check("ose-endpoint", "Endpoint OSE HTTPS", secureEndpoint(tenant.getOseBaseUrl()), true,
                "Configura la URL HTTPS del adaptador del OSE contratado."));
            checks.add(check("ose-token", "Credencial OSE", resolves(tenant.getOseApiToken()), true,
                "Guarda el token OSE en el secret store y configura su referencia secret://."));
        }

        if (trustAnchors.isPresent() || !"BETA".equals(tenant.getEnvironment())) {
            boolean valid;
            try {
                FiscalSigning.load(tenant, certsBasePath, trustAnchors, secretResolver);
                valid = true;
            } catch (Exception invalidChain) {
                valid = false;
            }
            checks.add(check("certificate-chain", "Cadena PKIX del firmante", valid, true,
                "Revisa las CA de confianza del operador y la cadena del PKCS#12."));
        }
        boolean certificateMetadata = present(tenant.getCertificateFile())
            && present(tenant.getCertificateAlias())
            && tenant.getCertificateValidTo() != null;
        checks.add(check("certificate-metadata", "Identidad de firma", certificateMetadata, true,
            "Carga un certificado PKCS#12 válido desde Configuración."));
        checks.add(check("certificate-file", "Certificado montado", certificateFileExists(tenant), true,
            "Vuelve a cargar el certificado en el volumen persistente."));
        checks.add(check("certificate-password", "Contraseña del certificado",
            resolves(tenant.getCertificatePassword()), true,
            "Guarda la contraseña en el secret store y carga el certificado con esa referencia."));
        checks.add(check("certificate-validity", "Vigencia del certificado", certificateIsCurrent(tenant), true,
            "Carga un certificado actualmente vigente."));
        checks.add(check("sunat-endpoint", "Endpoint SUNAT seguro", endpointIsSafe(tenant), !ose,
            "Usa el endpoint HTTPS de SUNAT beta/homologación para la prueba."));
        checks.add(check("webhook", "Webhook de resultado", present(tenant.getWebhookUrl()), false,
            "Opcional: configura un webhook; GET por externalId seguirá siendo la fuente autoritativa."));

        boolean ready = checks.stream().filter(ReadinessCheck::required).allMatch(ReadinessCheck::ready);
        long blockers = checks.stream().filter(ReadinessCheck::required).filter(item -> !item.ready()).count();
        return new FiscalReadiness(tenant.getBusinessCode(), tenant.getEnvironment(),
            tenant.getSendMode() != null ? tenant.getSendMode().name() : null,
            ready, blockers, checks);
    }

    private ReadinessCheck check(String code, String label, boolean ready, boolean required, String action) {
        return new ReadinessCheck(code, label, ready, required, ready ? "Configurado" : action);
    }

    private boolean certificateFileExists(Tenant tenant) {
        if (!present(tenant.getCertificateFile())) return false;
        Path root = Path.of(certsBasePath).toAbsolutePath().normalize();
        Path certificate = root.resolve(tenant.getCertificateFile()).normalize();
        return certificate.startsWith(root) && Files.isRegularFile(certificate) && Files.isReadable(certificate);
    }

    private boolean certificateIsCurrent(Tenant tenant) {
        LocalDate today = fiscalClock.today();
        return tenant.getCertificateValidFrom() != null && tenant.getCertificateValidTo() != null
            && !tenant.getCertificateValidFrom().isAfter(today)
            && !tenant.getCertificateValidTo().isBefore(today);
    }

    private boolean endpointIsSafe(Tenant tenant) {
        String endpoint = tenant.getSunatEndpoint();
        if (!present(endpoint)) return true; // DocumentService selects the official endpoint for the environment.
        try {
            URI uri = URI.create(endpoint);
            return "https".equalsIgnoreCase(uri.getScheme()) && present(uri.getHost());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean secureEndpoint(String endpoint) {
        if (!present(endpoint)) return false;
        try {
            URI uri = URI.create(endpoint);
            return "https".equalsIgnoreCase(uri.getScheme()) && present(uri.getHost()) && uri.getUserInfo() == null;
        } catch (IllegalArgumentException error) { return false; }
    }

    private boolean resolves(String value) {
        if (!present(value)) return false;
        try {
            String resolved = secretResolver.resolve(value);
            return present(resolved);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return false;
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    public record FiscalReadiness(String businessCode, String environment, String sendMode,
                                  boolean ready, long blockers, List<ReadinessCheck> checks) {}

    public record ReadinessCheck(String code, String label, boolean ready, boolean required, String detail) {}
}
