-- The figures of the storage gauges, for every company in one read. The view runs as its owner, deliberately: row
-- security shows the application one company at a time. It gives away sums and counts, and names no user.
-- A company or user without a counter has used nothing and has the default. "Near" is what the API's figures call any
-- state but NORMAL: less than a tenth of the limit is left.
create view company_storage_figures as
  with user_figures as (
    select company_id,
           coalesce(counter.used_bytes, 0) as used_bytes,
           coalesce(counter.limit_bytes, storage_default.user_bytes) as limit_bytes
    from app_user
    full join user_storage counter using (company_id, sub)
    cross join storage_default
  ), near_limit as (
    select company_id, count(*) as users
    from user_figures
    where used_bytes >= limit_bytes
       or (limit_bytes - used_bytes) * 10 < limit_bytes
    group by company_id
  )
  select company.company_id,
         coalesce(counter.used_bytes, 0) as used_bytes,
         coalesce(counter.limit_bytes, storage_default.company_bytes) as limit_bytes,
         coalesce(near_limit.users, 0) as users_near_limit
  from company
  cross join storage_default
  left join company_storage counter using (company_id)
  left join near_limit using (company_id);

grant select on company_storage_figures to ${appRole};
