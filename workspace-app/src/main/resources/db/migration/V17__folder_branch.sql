-- Whether a folder has live subfolders the caller may list, so that a tree shows an expander only where one belongs.
-- Joined to the few folders of a tree by id: each row reads its folder's path once and stops at the first subfolder
-- found.
create view acl.folder_branch with (security_invoker = true) as
  select folder.node_id,
         folder.company_id,
         not passed.under_trash and exists (
           select 1
           from node subfolder
           left join lateral acl.scope_level(subfolder.node_id, caller.attributes) own on true
           where subfolder.parent_id = folder.node_id
             and subfolder.kind_rank = 0
             and subfolder.deleted_at is null
             and acl.granted_level(own.level, passed.passes_down, passed.owner_on_path,
                                   coalesce(subfolder.owner = caller.sub, false), caller.role_level) >= 1
         ) as has_subfolders
  from node folder
  join acl.caller caller on caller.company_id = folder.company_id
  cross join lateral acl.folder_access(folder.company_id, folder.node_id, caller.sub, caller.attributes) passed
  where folder.kind_rank = 0;

grant select on acl.folder_branch to ${appRole};
