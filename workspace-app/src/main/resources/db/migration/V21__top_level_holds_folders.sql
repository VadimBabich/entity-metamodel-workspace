-- The top-level listing shows folders and the shared list skips the root's children, so a file under the root would
-- be visible to no list. A check constraint cannot see the parent row, hence a trigger, which sees new rows only: a
-- database that already holds such a file stops here, to have the file moved by hand.
do $$
begin
  if exists (
       select 1
       from node file
       join node root on root.company_id = file.company_id and root.node_id = file.parent_id
       where file.kind_rank = 1
         and root.parent_id is null) then
    raise exception 'files sit directly under a root; move each into a folder before this migration';
  end if;
end
$$;

create function node_top_level_holds_folders() returns trigger
language plpgsql set search_path = pg_catalog, public, pg_temp as $$
begin
  if new.kind_rank = 1 and exists (
       select 1 from node parent
       where parent.company_id = new.company_id
         and parent.node_id = new.parent_id
         and parent.parent_id is null) then
    raise exception 'a file cannot sit directly under the root'
      using errcode = 'check_violation', constraint = 'node_top_level_holds_folders';
  end if;

  return new;
end
$$;

create trigger node_top_level_holds_folders before insert or update of parent_id, kind_rank on node
  for each row execute function node_top_level_holds_folders();
