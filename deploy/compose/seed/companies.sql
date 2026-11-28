-- Waits for the function, not the company table: the table exists several migrations before the access model does.
do $$
begin
  for attempt in 1..60 loop
    exit when to_regprocedure('acl.write_default_policy(bigint)') is not null;
    commit;
    perform pg_sleep(2);
  end loop;

  if to_regprocedure('acl.write_default_policy(bigint)') is null then
    raise exception 'no access model after two minutes: start the application first, it runs the migrations';
  end if;
end
$$;

insert into company (alias, name) values
  ('acme', 'Acme'),
  ('globex', 'Globex')
on conflict (alias) do nothing;

-- Every company, not only the two above: a database kept from before the access model has companies without one.
select acl.write_default_policy(company_id) from company;
