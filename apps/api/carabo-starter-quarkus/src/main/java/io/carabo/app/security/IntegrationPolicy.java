package io.carabo.app.security;

import jakarta.ws.rs.HttpMethod;
import java.util.Set;

/** Least-privilege policy for machine credentials. */
final class IntegrationPolicy {
    private IntegrationPolicy() {}

    static boolean permits(String path, String method, Set<String> scopes) {
        if (HttpMethod.POST.equals(method) && path.equals("/external-documents")) return scopes.contains("DOCUMENT_IMPORT");
        if (HttpMethod.GET.equals(method) && path.matches("/external-documents/[0-9a-fA-F-]+(/xml|/cdr)?")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.POST.equals(method) && path.matches("/documents/[0-9a-fA-F-]+/customer-email")) return scopes.contains("DOCUMENT_EMIT");
        if (HttpMethod.GET.equals(method) && path.equals("/documents/identity")) return scopes.contains("DOCUMENT_READ");
        if (HttpMethod.POST.equals(method) && path.matches("/documents/[0-9a-fA-F-]+/status")) return scopes.contains("DOCUMENT_READ");
        if (HttpMethod.POST.equals(method) && path.equals("/documents/batch/void")) return scopes.contains("DOCUMENT_EMIT");
        if (HttpMethod.POST.equals(method) && path.matches("/(documents|dispatch-guides)/[0-9a-fA-F-]+/retry")) return scopes.contains("DOCUMENT_EMIT");
        if (HttpMethod.GET.equals(method) && (path.startsWith("/documents/batch/ticket/") || path.startsWith("/documents/batch/operations"))) return scopes.contains("DOCUMENT_READ");
        if (HttpMethod.POST.equals(method) && (path.equals("/documents/ingest") || path.equals("/documents/ingestion-batches"))) {
            return scopes.contains("DOCUMENT_INGEST");
        }
        if (HttpMethod.POST.equals(method) && (path.equals("/documents/validate") || path.equals("/documents/validate-batch"))) {
            return scopes.contains("DOCUMENT_INGEST");
        }
        if (HttpMethod.POST.equals(method) && path.equals("/documents/emit")) {
            return scopes.contains("DOCUMENT_EMIT");
        }
        if (HttpMethod.POST.equals(method) && path.equals("/dispatch-guides/emit")) {
            return scopes.contains("DOCUMENT_EMIT");
        }
        if (HttpMethod.POST.equals(method) && path.equals("/dispatch-guides/validate")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.GET.equals(method) && path.startsWith("/documents/external/")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.GET.equals(method) && path.matches("/documents/ingestion-batches/[0-9a-fA-F-]+(/export)?")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.GET.equals(method) && path.equals("/documents")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.GET.equals(method) && path.matches("/documents/[0-9a-fA-F-]+(/xml|/cdr|/pdf)?")) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.GET.equals(method) && (path.equals("/dispatch-guides/readiness") || path.equals("/dispatch-guides")
            || path.matches("/dispatch-guides/[0-9a-fA-F-]+(/xml|/cdr|/pdf)?"))) {
            return scopes.contains("DOCUMENT_READ");
        }
        if (HttpMethod.POST.equals(method) && path.matches("/dispatch-guides/[0-9a-fA-F-]+/status")) {
            return scopes.contains("DOCUMENT_READ");
        }
        return false;
    }
}
