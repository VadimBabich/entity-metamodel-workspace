-- The first days of the months that audit.record has, read from their names, which V26 and the function below give them.
create function audit.existing_months() returns setof date
language sql stable set search_path = pg_catalog, pg_temp as $$
  select to_date(right(month.relname, 7), 'YYYY_MM')
  from pg_inherits
  join pg_class month on month.oid = pg_inherits.inhrelid
  where pg_inherits.inhparent = 'audit.record'::regclass
$$;

-- The application's role owns nothing, so the job that maintains the months can do only what these functions offer.
-- Each call changes one month at most, so a month created or dropped stays so when the next one fails.
--
-- Created apart and then attached: `create table … partition of` would lock audit.record against every open change.
-- Without identity: an attached month takes its ids from audit.record.
create function audit.create_next_missing_month() returns date
language plpgsql security definer set search_path = pg_catalog, pg_temp set lock_timeout = '1s' as $$
declare
  current_month constant timestamp := date_trunc('month', now() at time zone 'UTC');
  missing_month timestamp;
  month_name text;
begin
  select min(planned.first_day) into missing_month
  from generate_series(current_month, current_month + interval '119 months', interval '1 month') as planned (first_day)
  where planned.first_day not in (select existing.first_day from audit.existing_months() as existing (first_day));

  if missing_month is null then
    return null;
  end if;

  month_name := 'record_' || to_char(missing_month, 'YYYY_MM');

  execute format('create table audit.%I (like audit.record including all excluding identity)', month_name);
  execute format(
    'alter table audit.record attach partition audit.%I for values from (%L) to (%L)',
    month_name,
    missing_month at time zone 'UTC',
    (missing_month + interval '1 month') at time zone 'UTC');

  return missing_month;
end
$$;

-- A drop needs audit.record for itself, and while it waits for an open change every other change waits behind it. The
-- timeout ends that wait. It counts for each lock: audit.record, then the month.
--
-- The limit of one month holds whatever the application asks for: a mistake there cannot empty the trail.
create function audit.drop_oldest_month_before(p_first_kept date) returns date
language plpgsql security definer set search_path = pg_catalog, pg_temp set lock_timeout = '1s' as $$
declare
  one_month_ago constant date := (now() at time zone 'UTC') - interval '1 month';
  expired_month date;
begin
  if (p_first_kept <= one_month_ago) is not true then
    raise exception 'the first month kept starts on % at the latest, not on %',
      one_month_ago, coalesce(p_first_kept::text, 'no date')
      using errcode = 'invalid_parameter_value';
  end if;

  select min(existing.first_day) into expired_month
  from audit.existing_months() as existing (first_day)
  where existing.first_day + interval '1 month' <= p_first_kept;

  if expired_month is null then
    return null;
  end if;

  execute format('drop table audit.%I', 'record_' || to_char(expired_month, 'YYYY_MM'));

  return expired_month;
end
$$;

-- Only the months without a gap: a later one behind a gap helps nobody.
create function audit.months_ahead() returns integer
language sql stable security definer set search_path = pg_catalog, pg_temp as $$
  select count(*)::integer
  from (
    select existing.first_day, row_number() over (order by existing.first_day) as months_from_now
    from audit.existing_months() as existing (first_day)
    where existing.first_day > (now() at time zone 'UTC')::date
  ) following
  where following.first_day =
    date_trunc('month', now() at time zone 'UTC') + make_interval(months => following.months_from_now::integer)
$$;

revoke execute on function audit.existing_months() from public;
revoke execute on function audit.create_next_missing_month() from public;
revoke execute on function audit.drop_oldest_month_before(date) from public;
revoke execute on function audit.months_ahead() from public;

grant execute on function audit.create_next_missing_month() to ${appRole};
grant execute on function audit.drop_oldest_month_before(date) to ${appRole};
grant execute on function audit.months_ahead() to ${appRole};
