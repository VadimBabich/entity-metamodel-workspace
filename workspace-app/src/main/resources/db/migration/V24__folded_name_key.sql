-- Two names that differ by case or by Unicode form are one name: the key folds both, while the name stays as typed.
-- The collation is named because the database's own may be libc's, whose casefold is lower(). The builtin provider
-- changes its Unicode tables only with a major PostgreSQL version. After such an upgrade recompute the stored keys:
--   alter table node alter column name_key set expression as (node_name_key(name));
-- A reindex would rebuild the index from the old keys, and an update of name would move modified_at. The statement
-- fails on two names the new tables fold together.
create function node_name_key(p_name text) returns text
language sql immutable parallel safe as $$
  select normalize(casefold(normalize(p_name, NFC) collate pg_unicode_fast), NFC)
$$;

do $$
begin
  if exists (
       select 1
       from node
       where deleted_at is null
       group by company_id, parent_id, node_name_key(name)
       having count(*) > 1) then
    raise exception 'live siblings differ only by case or Unicode form; rename one of each pair before this migration';
  end if;
end
$$;

alter table node add column name_key text generated always as (node_name_key(name)) stored;

drop index node_live_name;

create unique index node_live_name on node (company_id, parent_id, name_key) nulls not distinct
  where deleted_at is null;
