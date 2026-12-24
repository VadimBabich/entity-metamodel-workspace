-- Analyzed while a table is nearly empty, company_id looks unique. A query by company and parent, file or version may
-- then read the whole company through another index for each row, also one that a foreign key fires: a purge of twenty
-- thousand items took 38 s instead of 2.4 s. One distinct value tells the planner that the company alone narrows
-- nothing. A guess at the number of companies does not do: it made the rows of a large one look few, and its listings
-- were sorted instead of read in index order.
alter table node alter column company_id set (n_distinct = 1);
alter table version alter column company_id set (n_distinct = 1);
alter table rendition alter column company_id set (n_distinct = 1);

-- The setting counts only from the next analysis on.
analyze node, version, rendition;
