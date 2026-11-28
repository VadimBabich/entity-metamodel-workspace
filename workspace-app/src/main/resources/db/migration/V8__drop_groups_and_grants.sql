drop table group_membership;

drop table user_group;

drop table acl.access_grant;

alter table app_user drop column memberships_loaded_at;
