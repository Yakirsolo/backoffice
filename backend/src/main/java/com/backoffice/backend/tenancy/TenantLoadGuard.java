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
 */
public class TenantLoadGuard implements PostLoadEventListener {

    @Override
    public void onPostLoad(PostLoadEvent event) {
        if (!(event.getEntity() instanceof TenantOwned owned)) {
            return;
        }
        UUID current = TenantContext.current();
        if (TenantContext.ROOT.equals(current)) {
            return;
        }
        if (!current.equals(owned.getTenantId())) {
            throw new NotFoundException("Not found");
        }
    }
}
