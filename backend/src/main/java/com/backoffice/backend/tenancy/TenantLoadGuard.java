package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.TenantOwned;
import com.backoffice.backend.exception.NotFoundException;
import org.hibernate.event.spi.PostLoadEvent;
import org.hibernate.event.spi.PostLoadEventListener;

import java.util.UUID;

/**
 * Closes the gap @TenantId leaves open: Hibernate filters queries by tenant, but not loads by
 * primary key (findById / find / lazy associations). Any tenant-owned entity loaded for a
 * different tenant is reported as "not found" — the same answer as a missing id, so another
 * tenant's ids can't even be confirmed to exist.
 *
 * Backstop only: TenantAwareJpaRepository.findById already uses a tenant-filtered query, so in normal
 * use another tenant's row is simply absent. Throwing here marks the transaction rollback-only, so
 * code that catches this cannot commit partial work (UnexpectedRollbackException instead).
 */
public class TenantLoadGuard implements PostLoadEventListener {

    @Override
    public void onPostLoad(PostLoadEvent event) {
        if (!(event.getEntity() instanceof TenantOwned owned)) {
            return;
        }
        // The tenant the Hibernate session was opened with - what its queries filter on - not the thread's
        // current scope, so a load can never be checked against a different tenant than the session's.
        Object sessionTenant = event.getSession().getTenantIdentifierValue();
        UUID current = sessionTenant instanceof UUID id ? id : TenantContext.NO_TENANT;
        if (TenantContext.ROOT.equals(current)) {
            return;
        }
        if (!current.equals(owned.getTenantId())) {
            throw new NotFoundException("Not found");
        }
    }
}
