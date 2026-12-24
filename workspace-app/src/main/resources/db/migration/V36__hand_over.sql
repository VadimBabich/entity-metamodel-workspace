grant update (owner) on node to ${appRole};

-- Only a stand-in hands an item over, and only an inactive owner's: an active owner may not, and neither may a caller
-- whom a policy gives assign.
create view acl.hand_over_permission with (security_invoker = true) as
  select allowed.node_id,
         allowed.company_id,
         allowed.can_assign
           and caller.stands_in
           and acl.owner_is_inactive(item.company_id, item.owner) as can_hand_over
  from acl.node_permission allowed
  join node item
    on item.node_id = allowed.node_id
   and item.parent_id = allowed.parent_id
   and item.company_id = allowed.company_id
  join acl.caller caller on caller.company_id = allowed.company_id;

grant select on acl.hand_over_permission to ${appRole};
