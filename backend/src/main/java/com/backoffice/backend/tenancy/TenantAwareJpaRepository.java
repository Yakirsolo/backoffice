package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.TenantOwned;
import jakarta.persistence.EntityManager;
import org.springframework.data.jpa.repository.support.JpaEntityInformation;
import org.springframework.data.jpa.repository.support.SimpleJpaRepository;

import java.util.Optional;

/**
 * Base class for every repository. For tenant-owned entities, findById runs as a query instead of
 * EntityManager.find, so Hibernate's @TenantId filter applies: another tenant's row is simply
 * absent (Optional.empty -> the service's usual 404), and no exception is raised inside the session.
 * TenantLoadGuard still backs up the remaining by-primary-key paths (getReferenceById, lazy loads).
 */
public class TenantAwareJpaRepository<T, ID> extends SimpleJpaRepository<T, ID> {

    private final JpaEntityInformation<T, ?> entityInformation;
    private final EntityManager entityManager;

    public TenantAwareJpaRepository(JpaEntityInformation<T, ?> entityInformation, EntityManager entityManager) {
        super(entityInformation, entityManager);
        this.entityInformation = entityInformation;
        this.entityManager = entityManager;
    }

    @Override
    public Optional<T> findById(ID id) {
        if (id == null || !TenantOwned.class.isAssignableFrom(getDomainClass())) {
            return super.findById(id);
        }
        String jpql = "select e from " + entityInformation.getEntityName() + " e where e."
                + entityInformation.getRequiredIdAttribute().getName() + " = :id";
        return entityManager.createQuery(jpql, getDomainClass())
                .setParameter("id", id)
                .getResultStream()
                .findFirst();
    }
}
