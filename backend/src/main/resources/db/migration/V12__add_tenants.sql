-- Multi-tenancy, phase 1 (expand only). Every existing row becomes tenant #1.
-- Additive by design: nothing is dropped or rewritten. The tenant_id defaults exist only so the
-- previous app image can still insert rows if we roll back; a later migration removes them.

create table tenants (
    id uuid primary key default gen_random_uuid(),
    name varchar(255) not null,
    created_at timestamptz not null default now()
);

insert into tenants (id, name)
values (
    '00000000-0000-0000-0000-000000000001',
    coalesce((select coalesce(business_name, name) from users order by created_at limit 1), 'Tenant 1')
);

alter table users                 add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table customers             add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table progress_measurements add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table photos                add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table documents             add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table payments              add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table meetings              add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table timeline_events       add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table todos                 add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table expenses              add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);
alter table signature_requests    add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000001' references tenants(id);

create index idx_users_tenant_id                 on users(tenant_id);
create index idx_customers_tenant_id             on customers(tenant_id);
create index idx_progress_measurements_tenant_id on progress_measurements(tenant_id);
create index idx_photos_tenant_id                on photos(tenant_id);
create index idx_documents_tenant_id             on documents(tenant_id);
create index idx_payments_tenant_id              on payments(tenant_id);
create index idx_meetings_tenant_id              on meetings(tenant_id);
create index idx_timeline_events_tenant_id       on timeline_events(tenant_id);
create index idx_todos_tenant_id                 on todos(tenant_id);
create index idx_expenses_tenant_id              on expenses(tenant_id);
create index idx_signature_requests_tenant_id    on signature_requests(tenant_id);

-- Only the original (earliest) account becomes the platform admin; never grant it broadly.
alter table users add column platform_admin boolean not null default false;
update users set platform_admin = true where id = (select id from users order by created_at limit 1);
