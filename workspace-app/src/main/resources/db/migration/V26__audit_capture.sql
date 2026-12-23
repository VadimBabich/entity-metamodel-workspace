-- The application role gets nothing here, not even usage: the triggers below write as their owner, and no operation
-- reads the trail yet.
create schema audit;

-- One row per changed row, written in the transaction that makes the change. No foreign key: a record outlives its
-- item and its policy. By month, so that a month is removed by dropping its partition.
create table audit.record (
  record_id   bigint      generated always as identity,
  recorded_at timestamptz not null default now(),
  -- null only for a truncation, which belongs to no company
  company_id  bigint,
  actor       text        not null,
  request_id  text,
  subject     text        not null,
  action      text        not null,
  item_id     bigint,
  policy_id   bigint,
  changes     jsonb       not null default '{}',
  constraint record_pkey primary key (record_id, recorded_at),
  constraint record_subject_check check (subject in ('item', 'policy')),
  constraint record_action_check check (action in ('create', 'update', 'delete', 'truncate')),
  constraint record_company_id_item_id_check
    check (action = 'truncate' or (company_id is not null and item_id is not null)),
  constraint record_changes_check check (jsonb_typeof(changes) = 'object')
) partition by range (recorded_at);

-- Ten years from the month of installation. No default partition, deliberately: a change in a month without one
-- fails with its record, where a default would accept the rows and later refuse the month's own partition.
-- Months are counted without a time zone and read as UTC: in a session's own zone a summer-time change shifts them.
do $$
declare
  first_month constant timestamp := date_trunc('month', now() at time zone 'UTC');
  month_start timestamp;
begin
  for month_offset in 0..119 loop
    month_start := first_month + make_interval(months => month_offset);

    execute format(
      'create table audit.%I partition of audit.record for values from (%L) to (%L)',
      'record_' || to_char(month_start, 'YYYY_MM'),
      month_start at time zone 'UTC',
      (month_start + interval '1 month') at time zone 'UTC');
  end loop;
end
$$;

-- Who a record names: the caller of the transaction. Only the owning role may change without one, as migrations,
-- seeds and repairs do. Inside the triggers, which run as their owner, current_user is that role.
create function audit.actor() returns text
language plpgsql stable set search_path = pg_catalog, pg_temp as $$
declare
  caller constant text := nullif(current_setting('workspace.caller', true), '');
begin
  if caller is not null then
    return caller;
  end if;

  if session_user = current_user then
    return 'system:migration';
  end if;

  raise exception 'a change of an audited table needs workspace.caller set for its transaction'
    using errcode = 'AU001';
end
$$;

create function audit.request_id() returns text
language sql stable set search_path = pg_catalog, pg_temp as $$
  select nullif(current_setting('workspace.request_id', true), '')
$$;

-- The named columns whose value differs between two rows, each with its old and new value; a missing row is '{}'.
-- A JSON null counts as no value, so that a column that stays null is no change.
create function audit.column_changes(p_before jsonb, p_after jsonb, p_recorded text[]) returns jsonb
language sql immutable set search_path = pg_catalog, pg_temp as $$
  select coalesce(jsonb_object_agg(named.column_name, jsonb_build_object('old', named.old_value, 'new', named.new_value)),
                  '{}')
  from (
    select recorded.column_name,
           nullif(p_before -> recorded.column_name, 'null') as old_value,
           nullif(p_after -> recorded.column_name, 'null') as new_value
    from unnest(p_recorded) as recorded (column_name)
  ) named
  where named.old_value is distinct from named.new_value
$$;

-- What the database derives is left out: the size and the modifier follow a version, the media kind the content
-- type, the keys the name. An update that changes none of the recorded columns writes no record.
create function audit.record_item_changes() returns trigger
language plpgsql security definer
set search_path = pg_catalog, public, pg_temp
set enable_nestloop = off as $$
declare
  recorded constant text[] :=
    array['parent_id', 'kind_rank', 'name', 'owner', 'deleted_at', 'content_type', 'user_metadata'];
begin
  if tg_op = 'INSERT' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select created.company_id, audit.actor(), audit.request_id(), 'item', 'create', created.node_id,
           audit.column_changes('{}', to_jsonb(created), recorded)
    from created_rows created;
  elsif tg_op = 'UPDATE' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select after.company_id, audit.actor(), audit.request_id(), 'item', 'update', after.node_id, changed.columns
    from rows_after after
    join rows_before before on before.node_id = after.node_id
    cross join lateral audit.column_changes(to_jsonb(before), to_jsonb(after), recorded) as changed (columns)
    where changed.columns <> '{}';
  else
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, changes)
    select deleted.company_id, audit.actor(), audit.request_id(), 'item', 'delete', deleted.node_id,
           audit.column_changes(to_jsonb(deleted), '{}', recorded)
    from deleted_rows deleted;
  end if;

  return null;
end
$$;

create function audit.record_policy_changes() returns trigger
language plpgsql security definer
set search_path = pg_catalog, public, pg_temp
set enable_nestloop = off as $$
declare
  recorded constant text[] := array['attributes', 'level'];
begin
  if tg_op = 'INSERT' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, policy_id, changes)
    select created.company_id, audit.actor(), audit.request_id(), 'policy', 'create', created.node_id,
           created.access_policy_id, audit.column_changes('{}', to_jsonb(created), recorded)
    from created_rows created;
  elsif tg_op = 'UPDATE' then
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, policy_id, changes)
    select after.company_id, audit.actor(), audit.request_id(), 'policy', 'update', after.node_id,
           after.access_policy_id, changed.columns
    from rows_after after
    join rows_before before on before.access_policy_id = after.access_policy_id
    cross join lateral audit.column_changes(to_jsonb(before), to_jsonb(after), recorded) as changed (columns)
    where changed.columns <> '{}';
  else
    insert into audit.record (company_id, actor, request_id, subject, action, item_id, policy_id, changes)
    select deleted.company_id, audit.actor(), audit.request_id(), 'policy', 'delete', deleted.node_id,
           deleted.access_policy_id, audit.column_changes(to_jsonb(deleted), '{}', recorded)
    from deleted_rows deleted;
  end if;

  return null;
end
$$;

-- A truncation fires no row trigger and only the owning role may run one; without this it would leave no trace.
create function audit.record_truncation() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  insert into audit.record (actor, request_id, subject, action)
  values (audit.actor(), audit.request_id(), tg_argv[0], 'truncate');

  return null;
end
$$;

-- One trigger per event: a trigger with a transition table names a single event.
create trigger audit_item_created after insert on node
  referencing new table as created_rows
  for each statement execute function audit.record_item_changes();

create trigger audit_item_updated after update on node
  referencing old table as rows_before new table as rows_after
  for each statement execute function audit.record_item_changes();

create trigger audit_item_deleted after delete on node
  referencing old table as deleted_rows
  for each statement execute function audit.record_item_changes();

create trigger audit_item_truncated after truncate on node
  for each statement execute function audit.record_truncation('item');

create trigger audit_policy_created after insert on acl.access_policy
  referencing new table as created_rows
  for each statement execute function audit.record_policy_changes();

create trigger audit_policy_updated after update on acl.access_policy
  referencing old table as rows_before new table as rows_after
  for each statement execute function audit.record_policy_changes();

create trigger audit_policy_deleted after delete on acl.access_policy
  referencing old table as deleted_rows
  for each statement execute function audit.record_policy_changes();

create trigger audit_policy_truncated after truncate on acl.access_policy
  for each statement execute function audit.record_truncation('policy');
