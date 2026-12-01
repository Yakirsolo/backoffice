-- Multi-tenancy: make cross-tenant relationships impossible at the database level.
-- Every child row must reference a parent in the SAME tenant: (child_fk, tenant_id) -> parent(id, tenant_id).
--
-- Additive and backward compatible: the existing single-column FKs (and their ON DELETE CASCADE /
-- SET NULL behaviour) are kept unchanged; these composite FKs are extra checks (NO ACTION, MATCH SIMPLE,
-- so a NULL link still passes). All existing rows are in tenant #1 (V12), so every constraint validates.
-- The previous app version keeps working: its inserts take tenant #1 from the column default and
-- only ever reference tenant #1 parents.

alter table customers             add constraint uq_customers_id_tenant             unique (id, tenant_id);
alter table progress_measurements add constraint uq_progress_measurements_id_tenant unique (id, tenant_id);
alter table documents             add constraint uq_documents_id_tenant             unique (id, tenant_id);

alter table progress_measurements add constraint fk_progress_measurements_customer_tenant foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table photos                add constraint fk_photos_customer_tenant                foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table documents             add constraint fk_documents_customer_tenant             foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table payments              add constraint fk_payments_customer_tenant              foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table meetings              add constraint fk_meetings_customer_tenant              foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table timeline_events       add constraint fk_timeline_events_customer_tenant       foreign key (customer_id, tenant_id) references customers (id, tenant_id);
alter table signature_requests    add constraint fk_signature_requests_customer_tenant    foreign key (customer_id, tenant_id) references customers (id, tenant_id);

alter table photos                add constraint fk_photos_measurement_tenant             foreign key (measurement_id, tenant_id) references progress_measurements (id, tenant_id);
alter table signature_requests    add constraint fk_signature_requests_document_tenant    foreign key (document_id, tenant_id) references documents (id, tenant_id);
