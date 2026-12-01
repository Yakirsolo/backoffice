package com.backoffice.backend.tenancy;

import com.backoffice.backend.security.UserPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Which tenant the current thread acts for. Normally that's the logged-in user's tenant; code
 * paths with no logged-in user (public signing, startup jobs) set it explicitly via runAs/callAs.
 * Anything else resolves to NO_TENANT, which matches no rows and cannot insert (fail closed).
 */
public final class TenantContext {

    /** Matches no row; inserting with it violates the tenants foreign key. */
    public static final UUID NO_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000000");
    /** Hibernate's "root" tenant: bypasses tenant filtering. Only for audited system lookups. */
    public static final UUID ROOT = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

    private static final ThreadLocal<UUID> EXPLICIT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static UUID current() {
        UUID explicit = EXPLICIT.get();
        if (explicit != null) {
            return explicit;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal) {
            return principal.getTenantId();
        }
        return NO_TENANT;
    }

    /** The current real tenant; throws if there is none or the scope is root. */
    public static UUID requireTenant() {
        UUID tenant = current();
        if (NO_TENANT.equals(tenant) || ROOT.equals(tenant)) {
            throw new IllegalStateException("No tenant in scope");
        }
        return tenant;
    }

    public static <T> T callAs(UUID tenantId, Supplier<T> work) {
        // Hibernate fixes a session's tenant when the transaction opens; switching mid-transaction would make
        // queries filter on one tenant while new rows were stamped with another. Fail fast instead.
        if (TransactionSynchronizationManager.isActualTransactionActive() && !tenantId.equals(current())) {
            throw new IllegalStateException("Cannot change tenant scope inside an open transaction");
        }
        UUID previous = EXPLICIT.get();
        EXPLICIT.set(tenantId);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                EXPLICIT.remove();
            } else {
                EXPLICIT.set(previous);
            }
        }
    }

    public static void runAs(UUID tenantId, Runnable work) {
        callAs(tenantId, () -> {
            work.run();
            return null;
        });
    }

    /** Drops any explicit scope on this thread. Used at request boundaries (see TenantContextCleanupFilter). */
    public static void clear() {
        EXPLICIT.remove();
    }

    public static <T> T callAsRoot(Supplier<T> work) {
        return callAs(ROOT, work);
    }
}
