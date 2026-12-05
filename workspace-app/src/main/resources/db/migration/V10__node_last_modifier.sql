alter table node add column modified_by text;
alter table node add column modified_at timestamptz;

update node set modified_by = created_by, modified_at = created_at;

alter table node alter column modified_at set not null;

-- Like the creator, only the root folder has no last modifier.
alter table node add constraint node_parent_id_modified_by_check check ((parent_id is null) = (modified_by is null));

alter table node add constraint node_modified_at_check check (modified_at >= created_at);

-- An item never changed was last modified by its creator when it was created. Filled here so that every writer, the
-- root folder's trigger included, gets it from one rule, and both values come from the same insert.
create function node_created_is_last_modified() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
begin
  if new.modified_by is null then
    new.modified_by := new.created_by;
  end if;

  if new.modified_at is null then
    new.modified_at := new.created_at;
  end if;

  return new;
end
$$;

create trigger node_created_is_last_modified before insert on node
  for each row execute function node_created_is_last_modified();
