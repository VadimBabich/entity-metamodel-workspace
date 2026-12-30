-- The number of the transaction that wrote a record. By its time alone a program that copies the trail loses a record
-- that commits late; below the oldest open transaction no number can appear any more.
--
-- Two statements, deliberately: a constant default adds the column without rewriting the table, the function's would
-- rewrite every month. So 0 stands for a record from before this migration.
--
-- bigint, not xid8: the application's mapping does not know that type.
alter table audit.record add column tx_number bigint not null default 0;
alter table audit.record alter column tx_number set default pg_current_xact_id()::text::bigint;

create index record_by_transaction on audit.record (company_id, tx_number, record_id);
