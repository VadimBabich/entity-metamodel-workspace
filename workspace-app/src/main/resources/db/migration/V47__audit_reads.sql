-- A read of the trail changes no table, so no trigger can record it. Without a caller or a company in the transaction the
-- record cannot be written, and the call fails.
create function audit.record_read(p_details jsonb) returns void
language sql security definer set search_path = pg_catalog, pg_temp as $$
  insert into audit.record (company_id, actor, request_id, subject, action, details)
  values (nullif(current_setting('workspace.company_id', true), '')::bigint, audit.actor(), audit.request_id(),
          'audit', 'read', p_details)
$$;

revoke execute on function audit.record_read(jsonb) from public;
grant execute on function audit.record_read(jsonb) to ${appRole};
