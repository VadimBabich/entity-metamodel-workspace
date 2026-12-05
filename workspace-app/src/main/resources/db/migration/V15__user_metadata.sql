-- A flat map of strings an item's users set and search by: at most 20 pairs, a key of 1 to 128 characters, a value
-- of at most 256. A key holds no colon, because a search names a pair as key:value.
create function node_user_metadata_is_valid(metadata jsonb) returns boolean
language sql immutable set search_path = pg_catalog as $$
  select jsonb_typeof(metadata) = 'object'
     and (select count(*) <= 20
             and coalesce(bool_and(
                   jsonb_typeof(pair.value) = 'string'
                   and char_length(pair.key) between 1 and 128
                   and position(':' in pair.key) = 0
                   and char_length(pair.value #>> '{}') <= 256), true)
          from jsonb_each(case when jsonb_typeof(metadata) = 'object' then metadata else '{}' end) pair)
$$;

alter table node add column user_metadata jsonb not null default '{}';

alter table node add constraint node_user_metadata_check check (node_user_metadata_is_valid(user_metadata));
