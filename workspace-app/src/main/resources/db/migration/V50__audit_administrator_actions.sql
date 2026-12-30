-- First of all, and in one statement, so that the records are checked once: a delete of versions locks this table before
-- the storage counters, and in the other order the migration could deadlock with it.
alter table audit.record
  add column affected_subject text,
  drop constraint record_subject_check,
  add constraint record_subject_check
    check (subject in ('item', 'policy', 'tag', 'version', 'audit', 'request', 'storage-limit', 'user')),
  add constraint record_affected_subject_check
    check (case
             when affected_subject is null then subject <> 'user' or action = 'truncate'
             else subject in ('storage-limit', 'user')
           end);

create function audit.record_storage_limit_change() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
declare
  counter_before constant jsonb := coalesce(to_jsonb(old), '{}');
  counter_after constant jsonb := to_jsonb(new);
begin
  insert into audit.record (company_id, actor, request_id, subject, action, affected_subject, changes)
  values (new.company_id, audit.actor(), audit.request_id(), 'storage-limit', 'update', counter_after ->> 'sub',
          audit.column_changes(counter_before, counter_after, array['limit_bytes']));

  return null;
end
$$;

-- A mark is one row, so the status changes with an insert or a delete and never with an update.
create function audit.record_user_status_changes() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  if tg_op = 'INSERT' then
    insert into audit.record (company_id, actor, request_id, subject, action, affected_subject, changes)
    select marked.company_id, audit.actor(), audit.request_id(), 'user', 'update', marked.sub,
           '{"inactive": {"old": false, "new": true}}'
    from created_rows marked;
  else
    insert into audit.record (company_id, actor, request_id, subject, action, affected_subject, changes)
    select unmarked.company_id, audit.actor(), audit.request_id(), 'user', 'update', unmarked.sub,
           '{"inactive": {"old": true, "new": false}}'
    from deleted_rows unmarked;
  end if;

  return null;
end
$$;

-- For each row, unlike the other audit triggers: PostgreSQL allows no transition table beside a column list, and
-- without the list every charge of an upload would call the function.
create trigger audit_limit_set after insert on company_storage
  for each row when (new.limit_bytes is not null)
  execute function audit.record_storage_limit_change();

create trigger audit_limit_changed after update of limit_bytes on company_storage
  for each row when (old.limit_bytes is distinct from new.limit_bytes)
  execute function audit.record_storage_limit_change();

create trigger audit_limit_truncated after truncate on company_storage
  for each statement execute function audit.record_truncation('storage-limit');

create trigger audit_limit_set after insert on user_storage
  for each row when (new.limit_bytes is not null)
  execute function audit.record_storage_limit_change();

create trigger audit_limit_changed after update of limit_bytes on user_storage
  for each row when (old.limit_bytes is distinct from new.limit_bytes)
  execute function audit.record_storage_limit_change();

create trigger audit_limit_truncated after truncate on user_storage
  for each statement execute function audit.record_truncation('storage-limit');

create trigger audit_user_marked after insert on inactive_user
  referencing new table as created_rows
  for each statement execute function audit.record_user_status_changes();

create trigger audit_user_unmarked after delete on inactive_user
  referencing old table as deleted_rows
  for each statement execute function audit.record_user_status_changes();

create trigger audit_user_truncated after truncate on inactive_user
  for each statement execute function audit.record_truncation('user');

-- V46 gives the reason: named in a trigger on a temporary table, one of these would record made-up rows.
revoke execute on function audit.record_storage_limit_change(), audit.record_user_status_changes() from public;
