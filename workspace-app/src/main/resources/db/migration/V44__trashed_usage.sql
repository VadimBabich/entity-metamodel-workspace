-- The bytes of the versions in the trash, for each company and author. An item below a trashed folder has no mark of
-- its own, so the view walks down from every trashed folder. It walks the folders only and joins their files
-- afterwards: walked like a folder, each file costs an index lookup that finds nothing below it. "union", not "union
-- all": a folder or file with a mark of its own below another trashed folder is found twice and counts once.
create view trashed_usage with (security_invoker = true) as
  with recursive folder_in_trash as (
    select folder.company_id, folder.node_id
    from node folder
    where folder.deleted_at is not null
      and folder.kind_rank = 0
    union
    select child.company_id, child.node_id
    from folder_in_trash above
    join node child on child.company_id = above.company_id and child.parent_id = above.node_id
    where child.kind_rank = 0
  ), file_in_trash as (
    select file.company_id, file.node_id
    from node file
    where file.deleted_at is not null
      and file.kind_rank = 1
    union
    select file.company_id, file.node_id
    from folder_in_trash above
    join node file on file.company_id = above.company_id and file.parent_id = above.node_id
    where file.kind_rank = 1
  )
  select version.company_id, version.author, sum(version.size_bytes)::bigint as trashed_bytes
  from file_in_trash file
  join version on version.company_id = file.company_id and version.node_id = file.node_id
  group by version.company_id, version.author;

grant select on trashed_usage to ${appRole};
