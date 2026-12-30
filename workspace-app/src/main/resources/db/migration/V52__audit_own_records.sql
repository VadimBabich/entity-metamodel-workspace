-- Finds what others changed about a user; what they did is found by actor. Partial, because few records affect a user.
create index record_of_affected_user on audit.record (company_id, affected_subject, recorded_at desc, record_id desc)
  where affected_subject is not null;
