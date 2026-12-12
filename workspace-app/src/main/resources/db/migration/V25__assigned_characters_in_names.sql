-- The folded key is stable only for characters Unicode has assigned, and the database's tables say which those are:
-- the application's runtime may know an older or a newer Unicode.
alter table node add constraint node_name_assigned_check check (unicode_assigned(name));
