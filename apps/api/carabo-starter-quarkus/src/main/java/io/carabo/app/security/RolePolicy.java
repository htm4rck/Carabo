package io.carabo.app.security;

import jakarta.ws.rs.HttpMethod;

final class RolePolicy {
    private RolePolicy() {}

    static boolean permits(String path, String method, HumanAccessService.Access access) {
        if (!access.allowed()) return false;
        if (path.startsWith("/fiscal-reconciliation")) {
            return access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
        }
        if (path.startsWith("/external-documents")) {
            if (HttpMethod.GET.equals(method)) return access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
            return HttpMethod.POST.equals(method) && access.hasAny("ADMIN_Carabo", "ROOT_PLATFORM");
        }
        if (path.startsWith("/tenants") || path.startsWith("/fiscal-routes")) return access.hasAny("ADMIN_Carabo", "ROOT_PLATFORM");
        if (path.startsWith("/fiscal-status")) {
            return HttpMethod.GET.equals(method) && access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
        }
        if (path.startsWith("/integrations")) {
            if (HttpMethod.GET.equals(method)) return access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
            return access.hasAny("ADMIN_Carabo", "ROOT_PLATFORM");
        }
        if ((path.matches("/(documents|dispatch-guides)/[^/]+/retry") && HttpMethod.POST.equals(method))
            || path.startsWith("/documents/batch/") || path.equals("/documents/ingestion-batches")
            || path.startsWith("/documents/ingestion-batches/")) {
            return access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
        }
        if (path.startsWith("/operations/") && HttpMethod.POST.equals(method)) {
            return access.hasAny("SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
        }
        return access.hasAny("OPERATOR_Carabo", "SUPERVISOR_Carabo", "ADMIN_Carabo", "ROOT_PLATFORM");
    }
}
