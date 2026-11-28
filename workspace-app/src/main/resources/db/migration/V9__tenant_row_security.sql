-- Not forced: the tables' owner is the migration role, which the application never uses; forced, its later data
-- migrations would change no row and raise no error. A setting a finished transaction reset reads back as '', so
-- nullif turns it into no row instead of a cast error.
alter table node enable row level security;

create policy node_company on node
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

alter table acl.access_policy enable row level security;

create policy access_policy_company on acl.access_policy
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);
