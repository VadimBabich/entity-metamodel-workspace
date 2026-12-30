-- A refused request changes nothing, so no trigger can record it. The application calls this in a transaction of its
-- own once the refused one has ended: recorded inside that one, the record would be rolled back with it.
--
-- Only here is a hidden item told from a missing one, so the function returns nothing: the application must not learn
-- it either. A taken-over application could write refusals for any company with this, but never the record of a change.
--
-- The application stops waiting after 2 s. The lock timeout ends the statement then too: it would keep its connection.
create function audit.record_refusal(p_problem_code text, p_action text, p_item_id bigint, p_in_trash boolean,
                                     p_details jsonb, p_request_id text, p_company_alias text, p_token_subject text)
returns void
language plpgsql security definer set search_path = pg_catalog, public, pg_temp set lock_timeout = '2s' as $$
declare
  refused_company bigint := nullif(current_setting('workspace.company_id', true), '')::bigint;
  refused_caller text := nullif(current_setting('workspace.caller', true), '');
  refused_item bigint;
begin
  if (p_problem_code in ('permission-denied', 'quota-exceeded', 'item-not-found')) is not true then
    raise exception 'a refusal is recorded only for a permission, a storage limit or a hidden item, not for %',
      coalesce(p_problem_code, 'no problem')
      using errcode = 'invalid_parameter_value';
  end if;

  -- A caller refused by role was never resolved, and gets no user row here either.
  if refused_company is null or refused_caller is null then
    refused_caller := p_token_subject;
    refused_company := (select company.company_id from company where company.alias = p_company_alias);
  end if;

  if refused_company is null or refused_caller is null then
    return;
  end if;

  if p_problem_code = 'item-not-found' then
    select item.node_id into refused_item
    from node item
    join acl.restore_permission permission
      on permission.node_id = item.node_id
     and permission.parent_id = item.parent_id
     and permission.company_id = item.company_id
    where item.company_id = refused_company
      and item.node_id = p_item_id
      and not permission.visible
      and (item.deleted_at is not null or permission.under_trash) = p_in_trash;

    if refused_item is null then
      return;
    end if;
  else
    -- An id nobody checked yet: it enters the trail only as an item of the company.
    select item.node_id into refused_item
    from node item
    where item.company_id = refused_company and item.node_id = p_item_id;
  end if;

  -- Deliberate: only a hidden item is recorded, and a commit that waits for the disk would tell it from a missing one
  -- by the time of the answer. A crash of the database can lose the last refusals. Not in the function's SET clause,
  -- which ends with the function: the setting has to hold at the commit.
  perform set_config('synchronous_commit', 'off', true);

  insert into audit.record (company_id, actor, request_id, subject, action, outcome, problem_code, item_id, details)
  values (refused_company, refused_caller, coalesce(audit.request_id(), nullif(p_request_id, '')),
          case when refused_item is null then 'request' else 'item' end,
          p_action, 'refused', p_problem_code, refused_item, p_details);
end
$$;

revoke execute on function audit.record_refusal(text, text, bigint, boolean, jsonb, text, text, text) from public;
grant execute on function audit.record_refusal(text, text, bigint, boolean, jsonb, text, text, text) to ${appRole};
