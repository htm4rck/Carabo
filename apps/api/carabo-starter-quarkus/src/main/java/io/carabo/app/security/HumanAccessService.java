package io.carabo.app.security;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@ApplicationScoped
public class HumanAccessService {
    private final EntityManager entityManager;

    @Inject
    public HumanAccessService(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Transactional(Transactional.TxType.SUPPORTS)
    public List<AvailableBusiness> availableBusinesses(String userCode, boolean root) {
        return eligible(userCode, root, null);
    }

    private List<AvailableBusiness> eligible(String userCode, boolean root, String business) {
        if (userCode == null || userCode.isBlank()) return List.of();
        // Both discovery and direct requests use current account, membership and license.
        // A root claim cannot turn a regular or expired license into an administrator.
        var query = entityManager.createNativeQuery("""
            SELECT t.business_code,
                   COALESCE(NULLIF(b."businessName", ''), t.business_name, t.business_code),
                   COALESCE(string_agg(DISTINCT ubr."roleCode", ',' ORDER BY ubr."roleCode"), ''),
                   bool_or(l.type::text = 'root'),
                   COALESCE((SELECT p.mode = 'STANDALONE' FROM carabo.capture_profile p
                         WHERE p.business_code=t.business_code ORDER BY p.revision DESC LIMIT 1),false)
            FROM carabo.tenant t
            JOIN auth.user_business ub ON ub."businessCode" = t.business_code
              AND ub."userCode" = :userCode AND ub."isActive" = true
            JOIN auth."user" u ON u."userCode"=ub."userCode" AND u."isActive"
            JOIN setup.business b ON b."businessCode" = t.business_code AND b.deleted_at IS NULL
              AND b.status::text='ENABLED'
            JOIN auth.license l ON l."userCode"=u."userCode" AND l."isActive" AND l."deletedAt" IS NULL
              AND l.status::text='ASSIGNED' AND (l."expirationDate" IS NULL OR l."expirationDate">=CURRENT_DATE)
              AND ((l.type::text='root' AND :isRoot=true) OR (l.type::text<>'root' AND l."businessCode"=t.business_code))
            LEFT JOIN auth.license_pool pool ON pool.id=l."poolId"
            LEFT JOIN auth.user_business_role ubr ON ubr."userCode" = ub."userCode"
              AND ubr."businessCode" = ub."businessCode"
              AND lower(ubr."roleCode") IN ('admin_carabo', 'supervisor_carabo', 'operator_carabo')
            WHERE t.active = true AND (l."poolId" IS NULL OR (pool.status::text='ACTIVE'
              AND pool."deletedAt" IS NULL AND (pool."poolExpirationDate" IS NULL OR pool."poolExpirationDate">=CURRENT_DATE)))
            """ + (business == null ? "" : " AND t.business_code=:businessCode ") + """
            GROUP BY t.business_code, b."businessName", t.business_name
            HAVING bool_or(l.type::text = 'root') OR count(ubr."roleCode") > 0
            ORDER BY 2, 1
            """).setParameter("userCode", userCode).setParameter("isRoot", root);
        if (business != null) query.setParameter("businessCode", business);
        @SuppressWarnings("unchecked")
        List<Object[]> rows = query.getResultList();
        return rows.stream().map(row -> {
            List<String> roles = Boolean.TRUE.equals(row[3]) ? List.of("ROOT_PLATFORM") : List.of(row[2].toString().split(","));
            return new AvailableBusiness(row[0].toString(), row[1].toString(), roles.getFirst(), true, roles, Boolean.TRUE.equals(row[4]));
        }).toList();
    }

    public record AvailableBusiness(String businessCode, String businessName, String defaultRoleCode,
                                    boolean isActive, List<String> roles, boolean manualCapture) {}

    @Transactional(Transactional.TxType.SUPPORTS)
    public Access resolve(String userCode, String businessCode, boolean root) {
        if (businessCode == null || businessCode.isBlank()) return Access.denied();
        var rows = eligible(userCode, root, businessCode);
        if (rows.size() != 1) return Access.denied();
        var roles = Set.copyOf(rows.getFirst().roles());
        return new Access(true, roles.contains("ROOT_PLATFORM"), roles);
    }

    public record Access(boolean allowed, boolean root, Set<String> roles) {
        public static Access denied() { return new Access(false, false, Set.of()); }
        public boolean hasAny(String... expectedRoles) {
            if (root) return true;
            Set<String> normalized = new HashSet<>();
            roles.forEach(role -> normalized.add(role.toUpperCase(Locale.ROOT)));
            for (String expected : expectedRoles) if (normalized.contains(expected.toUpperCase(Locale.ROOT))) return true;
            return false;
        }
    }
}
