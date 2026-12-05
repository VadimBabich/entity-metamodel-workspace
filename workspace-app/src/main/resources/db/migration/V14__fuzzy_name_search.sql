-- pg_trgm is a trusted extension: the migration role, holding CREATE on the database, may install it.
-- No trigram index: the match operators are not leakproof, so under row security the application role cannot use
-- one as an index condition. A search filters the rows of its folder, and a closest-first page sorts the matches.
create extension if not exists pg_trgm;
