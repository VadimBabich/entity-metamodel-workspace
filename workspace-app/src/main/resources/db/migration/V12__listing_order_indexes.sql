-- A row comparison seeks only when every column runs one way, and a name cannot be negated, so an order of mixed
-- directions needs its other columns reversed. The reversed values are stored columns, not index expressions: under
-- row security the planner applies only leakproof conditions to an index, and negation is not leakproof, while a
-- comparison of plain columns is.
-- One statement: each stored column added on its own would rewrite the table again.
alter table node
  add column kind_rank_reversed smallint generated always as (-kind_rank) stored,
  add column size_bytes_reversed bigint generated always as (-size_bytes) stored,
  add column modified_at_reversed bigint
    generated always as ((extract(epoch from (timestamptz 'epoch' - modified_at)) * 1000000)::bigint) stored;

-- One index per offered listing order, so a page seeks after its anchor instead of sorting the folder.
create index node_listing_by_name_descending on node (parent_id, kind_rank_reversed, name, node_id);

create index node_listing_by_size on node (parent_id, kind_rank, size_bytes, name, node_id);
create index node_listing_by_size_descending on node (parent_id, kind_rank, size_bytes_reversed, name, node_id);
create index node_listing_by_size_name_descending
  on node (parent_id, kind_rank_reversed, size_bytes_reversed, name, node_id);
create index node_listing_by_size_descending_name_descending
  on node (parent_id, kind_rank_reversed, size_bytes, name, node_id);

create index node_listing_by_modified on node (parent_id, kind_rank, modified_at, name, node_id);
create index node_listing_by_modified_descending on node (parent_id, kind_rank, modified_at_reversed, name, node_id);
create index node_listing_by_modified_name_descending
  on node (parent_id, kind_rank_reversed, modified_at_reversed, name, node_id);
create index node_listing_by_modified_descending_name_descending
  on node (parent_id, kind_rank_reversed, modified_at, name, node_id);
