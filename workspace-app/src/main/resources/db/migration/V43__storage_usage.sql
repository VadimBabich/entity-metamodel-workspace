-- The limits of whoever has none of their own. The database refuses a charge, so it must know them.
-- R__storage_defaults.sql follows the settings at each start; they are written here too, so that they are never 0.
create table storage_default (
  only_row      boolean not null default true,
  company_bytes bigint  not null,
  user_bytes    bigint  not null,
  constraint storage_default_pkey primary key (only_row),
  constraint storage_default_only_row_check check (only_row),
  constraint storage_default_company_bytes_check check (company_bytes between 0 and 9007199254740991),
  constraint storage_default_user_bytes_check check (user_bytes between 0 and 9007199254740991)
);

insert into storage_default (company_bytes, user_bytes)
values (pg_size_bytes('${companyStorageDefault}'), pg_size_bytes('${userStorageDefault}'));

-- Every upload of a company updates its row, so the pages keep room for the new row versions.
create table company_storage (
  company_id  bigint      not null,
  used_bytes  bigint      not null default 0,
  -- null for the default
  limit_bytes bigint,
  changed_by  text,
  changed_at  timestamptz,
  constraint company_storage_pkey primary key (company_id),
  constraint company_storage_company_id_fkey foreign key (company_id)
    references company (company_id) on delete restrict,
  constraint company_storage_used_bytes_check check (used_bytes >= 0),
  constraint company_storage_limit_bytes_check check (limit_bytes between 0 and 9007199254740991)
) with (fillfactor = 50);

-- No foreign key to app_user: a version's author may have no row there, and a limit may be set for a subject that
-- never signed in.
create table user_storage (
  company_id  bigint      not null,
  sub         text        not null,
  used_bytes  bigint      not null default 0,
  -- null for the default
  limit_bytes bigint,
  changed_by  text,
  changed_at  timestamptz,
  constraint user_storage_pkey primary key (company_id, sub),
  constraint user_storage_company_id_fkey foreign key (company_id) references company (company_id) on delete restrict,
  constraint user_storage_used_bytes_check check (used_bytes >= 0),
  constraint user_storage_limit_bytes_check check (limit_bytes between 0 and 9007199254740991)
) with (fillfactor = 50);

alter table company_storage enable row level security;

create policy company_storage_company on company_storage
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

alter table user_storage enable row level security;

create policy user_storage_company on user_storage
  using (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint)
  with check (company_id = nullif(current_setting('workspace.company_id', true), '')::bigint);

-- A limit is timed by the database, as a policy's level is. A row that a charge created has no changer and no time.
create function storage_limit_is_set_now() returns trigger
language plpgsql set search_path = pg_catalog, pg_temp as $$
begin
  if new.changed_by is null then
    new.changed_at := null;
  else
    new.changed_at := now();
  end if;

  return new;
end
$$;

create trigger storage_limit_is_set_now before insert or update of changed_by on company_storage
  for each row execute function storage_limit_is_set_now();

create trigger storage_limit_is_set_now before insert or update of changed_by on user_storage
  for each row execute function storage_limit_is_set_now();

-- The limit is compared in the update itself: a charge that waited for another's row then sees what that one left.
-- Whoever changes both counters takes the company's row first, so two of them never wait for each other.
create function version_is_charged() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  insert into company_storage (company_id) values (new.company_id) on conflict do nothing;

  update company_storage counter
  set used_bytes = counter.used_bytes + new.size_bytes
  from storage_default
  where counter.company_id = new.company_id
    and counter.used_bytes + new.size_bytes <= coalesce(counter.limit_bytes, storage_default.company_bytes);

  if not found then
    raise exception 'the storage limit of the company is reached'
      using errcode = 'QT001', detail = (
        select json_build_object(
          'scope', 'company',
          'limit', coalesce(counter.limit_bytes, storage_default.company_bytes),
          'used', counter.used_bytes,
          'requested', new.size_bytes)
        from company_storage counter
        cross join storage_default
        where counter.company_id = new.company_id);
  end if;

  insert into user_storage (company_id, sub) values (new.company_id, new.author) on conflict do nothing;

  update user_storage counter
  set used_bytes = counter.used_bytes + new.size_bytes
  from storage_default
  where counter.company_id = new.company_id
    and counter.sub = new.author
    and counter.used_bytes + new.size_bytes <= coalesce(counter.limit_bytes, storage_default.user_bytes);

  if not found then
    raise exception 'the storage limit of the user is reached'
      using errcode = 'QT001', detail = (
        select json_build_object(
          'scope', 'user',
          'limit', coalesce(counter.limit_bytes, storage_default.user_bytes),
          'used', counter.used_bytes,
          'requested', new.size_bytes)
        from user_storage counter
        cross join storage_default
        where counter.company_id = new.company_id
          and counter.sub = new.author);
  end if;

  return null;
end
$$;

-- Deferred, so that a transaction holds the company's counter only while it commits.
create constraint trigger version_is_charged after insert on version
  deferrable initially deferred
  for each row execute function version_is_charged();

-- Takes the bytes of each author as {"author": bytes}.
create function release_storage(p_company_id bigint, p_bytes_by_author jsonb) returns void
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  -- A version of this same transaction may not be charged yet. Charged after the stop at zero, it would stay counted.
  set constraints version_is_charged immediate;

  -- Only a row can keep the repair waiting for this transaction.
  insert into company_storage (company_id) values (p_company_id) on conflict do nothing;

  -- Stops at zero: a counter that is too low must never block a delete.
  update company_storage counter
  set used_bytes = greatest(counter.used_bytes - released.bytes, 0)
  from (select sum(bytes::bigint) as bytes from jsonb_each_text(p_bytes_by_author) as author (sub, bytes)) released
  where counter.company_id = p_company_id;

  perform 1
  from user_storage counter
  where counter.company_id = p_company_id
    and counter.sub in (select jsonb_object_keys(p_bytes_by_author))
  order by counter.sub
  for no key update;

  update user_storage counter
  set used_bytes = greatest(counter.used_bytes - released.bytes::bigint, 0)
  from jsonb_each_text(p_bytes_by_author) as released (sub, bytes)
  where counter.company_id = p_company_id
    and counter.sub = released.sub;
end
$$;

create function versions_are_released() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp as $$
declare
  released record;
begin
  for released in
    select company_id, jsonb_object_agg(author, bytes) as bytes_by_author
    from (
      select company_id, author, sum(size_bytes) as bytes
      from deleted_versions
      group by company_id, author
    ) bytes_of_each_author
    group by company_id
    order by company_id
  loop
    perform release_storage(released.company_id, released.bytes_by_author);
  end loop;

  return null;
end
$$;

-- For each statement: a release for each row took five seconds for twenty thousand versions. By its name it fires
-- after version_releases_its_blob, so that the counters are taken behind the blobs.
create trigger versions_are_released after delete on version
  referencing old table as deleted_versions
  for each statement
  -- The purge deletes inside a trigger, and releases the bytes itself, last.
  when (pg_trigger_depth() = 0)
  execute function versions_are_released();

-- Adds the release. It goes last, behind the unused tags, because a copy takes the lock on the company's tags before
-- it is charged: in the other order the two could each wait for the other.
create or replace function purge_item_with_all_below() returns trigger
language plpgsql security definer set search_path = pg_catalog, public, pg_temp
  set plan_cache_mode = force_custom_plan as $$
declare
  locked_ids bigint[];
  removed_ids bigint[];
  left_tag_ids bigint[];
  released_bytes jsonb;
begin
  perform 1
  from node item
  where item.company_id = old.company_id
    and item.node_id = old.node_id
    and item.deleted_at = old.trashed_at
  for update;

  if not found then
    return null;
  end if;

  select array_agg(found_id) into locked_ids
  from node_ids_within(old.company_id, old.node_id) as found_id;

  perform 1
  from node item
  where item.company_id = old.company_id and item.node_id = any (locked_ids)
  order by item.node_id
  for update;

  select array_agg(still_within.node_id) into removed_ids
  from (
    select unnest(locked_ids) as node_id
    intersect
    select node_ids_within(old.company_id, old.node_id)
  ) still_within;

  delete from rendition
  using version
  where version.company_id = old.company_id
    and version.node_id = any (removed_ids)
    and rendition.company_id = version.company_id
    and rendition.version_id = version.version_id;

  with removed_versions as (
    delete from version
    where company_id = old.company_id and node_id = any (removed_ids)
    returning author, size_bytes
  ), bytes_of_each_author as (
    select author, sum(size_bytes) as bytes from removed_versions group by author
  )
  select jsonb_object_agg(author, bytes) into released_bytes from bytes_of_each_author;

  with removed_links as (
    delete from item_tag
    where company_id = old.company_id and node_id = any (removed_ids)
    returning tag_id
  )
  select array_agg(distinct tag_id) into left_tag_ids from removed_links;

  delete from acl.access_policy where company_id = old.company_id and node_id = any (removed_ids);
  delete from node where company_id = old.company_id and node_id = any (removed_ids);

  if left_tag_ids is not null then
    perform unused_tags_are_gone(old.company_id, left_tag_ids);
  end if;

  if released_bytes is not null then
    perform release_storage(old.company_id, released_bytes);
  end if;

  return old;
end
$$;

-- Returns the counters that were wrong; the subject is null for the company's own.
create function repair_storage_counters(p_company_id bigint)
returns table (subject text, recorded_bytes bigint, actual_bytes bigint)
language plpgsql volatile security definer set search_path = pg_catalog, public, pg_temp as $$
begin
  insert into company_storage (company_id) values (p_company_id) on conflict do nothing;

  -- In a statement of its own: the later ones then see all that a charge or a release committed before it let the row
  -- go. This holds at read committed only.
  perform 1 from company_storage where company_id = p_company_id for no key update;

  return query
    update company_storage counter
    set used_bytes = stored.bytes
    from (
      select coalesce(sum(version.size_bytes), 0)::bigint as bytes
      from version
      where version.company_id = p_company_id
    ) stored
    where counter.company_id = p_company_id
      and counter.used_bytes <> stored.bytes
    returning null::text, old.used_bytes, new.used_bytes;

  -- Never "do nothing": an administrator who sets a limit takes the user's row only, and may create it meanwhile.
  return query
    insert into user_storage as counter (company_id, sub, used_bytes)
    select p_company_id, sub, coalesce(stored.bytes, 0)
    from (
      select version.author as sub, sum(version.size_bytes)::bigint as bytes
      from version
      where version.company_id = p_company_id
      group by version.author
    ) stored
    full join (
      select user_storage.sub, user_storage.used_bytes
      from user_storage
      where user_storage.company_id = p_company_id
    ) recorded using (sub)
    where coalesce(recorded.used_bytes, 0) <> coalesce(stored.bytes, 0)
    order by sub
    on conflict (company_id, sub) do update set used_bytes = excluded.used_bytes
    returning counter.sub, coalesce(old.used_bytes, 0), new.used_bytes;
end
$$;

-- After the triggers, whose creation keeps writers from version until this migration commits: no version is missed.
insert into company_storage (company_id, used_bytes)
select company_id, sum(size_bytes)
from version
group by company_id;

insert into user_storage (company_id, sub, used_bytes)
select company_id, author, sum(size_bytes)
from version
group by company_id, author;

-- By column: the bytes used and the time are the database's.
grant select on storage_default, company_storage, user_storage to ${appRole};
grant insert (company_id, limit_bytes, changed_by) on company_storage to ${appRole};
grant insert (company_id, sub, limit_bytes, changed_by) on user_storage to ${appRole};
grant update (limit_bytes, changed_by) on company_storage, user_storage to ${appRole};

-- The application could name one of these in a trigger on a temporary table of its own, and so charge, release or
-- purge for any company with rows it made up. A trigger that exists fires without this right.
revoke execute on function version_is_charged(), versions_are_released(), release_storage(bigint, jsonb),
  repair_storage_counters(bigint), purge_item_with_all_below() from public;
grant execute on function repair_storage_counters(bigint) to ${appRole};
