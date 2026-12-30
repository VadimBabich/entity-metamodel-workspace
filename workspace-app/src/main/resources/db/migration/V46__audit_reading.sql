-- Every change of a version locks a row of node before it writes to version or audit.record. Without this the migration
-- would take those two in the other order and could deadlock with an upload or a purge. Reads go on.
lock table node in exclusive mode;

-- Records from before these columns were all of changes that were made, which is what the defaults say.
alter table audit.record add column outcome text not null default 'succeeded';
alter table audit.record add column problem_code text;
alter table audit.record add column details jsonb not null default '{}';

alter table audit.record drop constraint record_subject_check;
alter table audit.record drop constraint record_action_check;
alter table audit.record drop constraint record_company_id_item_id_check;

alter table audit.record add constraint record_subject_check
  check (subject in ('item', 'policy', 'tag', 'version', 'audit', 'request'));
alter table audit.record add constraint record_action_check
  check (action in ('create', 'update', 'delete', 'truncate', 'read'));
alter table audit.record add constraint record_outcome_check check (outcome in ('succeeded', 'refused'));
alter table audit.record add constraint record_problem_code_check
  check ((outcome = 'refused') = (problem_code is not null));
alter table audit.record add constraint record_company_id_check check (action = 'truncate' or company_id is not null);
alter table audit.record add constraint record_item_id_check
  check (action = 'truncate' or (subject in ('item', 'policy', 'tag', 'version')) = (item_id is not null));
alter table audit.record add constraint record_details_check check (jsonb_typeof(details) = 'object');

create index record_newest_first on audit.record (company_id, recorded_at desc, record_id desc);
create index record_of_item on audit.record (company_id, item_id, recorded_at desc, record_id desc);
create index record_of_actor on audit.record (company_id, actor, recorded_at desc, record_id desc);
create index record_refused on audit.record (company_id, recorded_at desc, record_id desc)
  where outcome = 'refused';

-- Not forced, or the triggers, which write as the owner, could record no truncation: it has no company. For the same
-- reason only the owner can read the record of one. The months have no row security, and so get no grant.
alter table audit.record enable row level security;

create policy record_company on audit.record
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

grant usage on schema audit to ${appRole};
grant select on audit.record to ${appRole};

create function audit.record_version_changes() returns trigger
language plpgsql security definer
set search_path = pg_catalog, public, pg_temp
set enable_nestloop = off as $$
declare
  recorded constant text[] := array['version_id', 'size_bytes', 'content_type', 'author'];
begin
  if tg_op = 'INSERT' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select created.company_id, audit.actor(), audit.request_id(), 'version', 'create', created.node_id,
           audit.column_changes('{}', to_jsonb(created), recorded)
    from created_rows created;
  else
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select deleted.company_id, audit.actor(), audit.request_id(), 'version', 'delete', deleted.node_id,
           audit.column_changes(to_jsonb(deleted), '{}', recorded)
    from deleted_rows deleted;
  end if;

  return null;
end
$$;

-- None for an update: a version never changes, and the application role may not update one.
create trigger audit_version_created after insert on version
  referencing new table as created_rows
  for each statement execute function audit.record_version_changes();

create trigger audit_version_deleted after delete on version
  referencing old table as deleted_rows
  for each statement execute function audit.record_version_changes();

create trigger audit_version_truncated after truncate on version
  for each statement execute function audit.record_truncation('version');

-- With usage granted, the application could name one of these in a trigger on a temporary table of its own, and so
-- write any record for any company. A trigger that exists fires without this right.
revoke execute on all functions in schema audit from public;
