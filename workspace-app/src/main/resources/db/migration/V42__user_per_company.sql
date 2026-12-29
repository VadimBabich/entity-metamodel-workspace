-- A person has a row in each of their companies, so work in one changes nothing in another.
alter table app_user
  drop constraint app_user_sub_key,
  add constraint app_user_company_id_sub_key unique (company_id, sub);

-- Only the company's own mark makes an owner inactive. V35 gives the reason for the cost.
create or replace function acl.owner_is_inactive(p_company bigint, p_owner text) returns boolean
language sql stable cost 1 set search_path = pg_catalog, public, pg_temp as $$
  select exists (select 1
                 from inactive_user mark
                 where mark.company_id = p_company and mark.sub = p_owner)
$$;
