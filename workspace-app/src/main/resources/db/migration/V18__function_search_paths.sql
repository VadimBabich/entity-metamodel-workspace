-- Unless pg_temp is named, PostgreSQL searches it first for tables, so a session's temporary table named node would
-- stand in for the real one inside these functions. acl.scope_level is left as it is: it names only acl.access_policy,
-- schema-qualified, and must keep no SET option so that PostgreSQL inlines it.
alter function company_root_folder() set search_path = pg_catalog, public, pg_temp;
alter function node_created_is_last_modified() set search_path = pg_catalog, public, pg_temp;
alter function node_media_kind_by_kind() set search_path = pg_catalog, public, pg_temp;
alter function acl.write_default_policy(bigint) set search_path = pg_catalog, public, pg_temp;
alter function acl.folder_access(bigint, bigint, text, jsonb) set search_path = pg_catalog, public, pg_temp;
alter function acl.listable_folders(bigint, integer, integer) set search_path = pg_catalog, public, pg_temp;
alter function acl.subtree_permission_of(bigint) set search_path = pg_catalog, public, pg_temp;
