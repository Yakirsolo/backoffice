package com.backoffice.backend.domain.entity;

import java.util.UUID;

/** Marks an entity whose rows belong to one tenant (filtered by Hibernate's @TenantId). */
public interface TenantOwned {
    UUID getTenantId();
}
