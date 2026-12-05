alter table node add column media_kind smallint;
alter table node add column content_type text;

update node set media_kind = case when kind_rank = 0 then 0 else 4 end;

alter table node alter column media_kind set not null;

-- The media kinds are numbered in the alphabetical order of their names (audio 1, document 2, image 3, other 4,
-- text 5, video 6), so sorting the numbers sorts the names and a reversed order is a negation. Folders carry 0, a
-- value outside the six, so no kind filter matches a folder and folders compare equal on the type key.
alter table node add constraint node_media_kind_check check (media_kind between 0 and 6);
alter table node add constraint node_kind_rank_media_kind_check check ((kind_rank = 0) = (media_kind = 0));
alter table node add constraint node_kind_rank_content_type_check check (kind_rank = 1 or content_type is null);

-- The bare media type in RFC 6838's name grammar (4.2), the form a filter can ask for: no parameters, and in lower
-- case, since media type names are case-insensitive.
alter table node add constraint node_content_type_check
  check (content_type ~ '^[a-z0-9][a-z0-9!#$&^_.+-]{0,126}/[a-z0-9][a-z0-9!#$&^_.+-]{0,126}$');

-- An upload sets a file's kind once, from the detected type; a file inserted without one, as seeds and
-- fixtures do, is "other". A folder is always 0.
create function node_media_kind_by_kind() returns trigger
language plpgsql set search_path = pg_catalog, public as $$
begin
  if new.media_kind is null then
    new.media_kind := case when new.kind_rank = 0 then 0 else 4 end;
  end if;

  return new;
end
$$;

create trigger node_media_kind_by_kind before insert on node
  for each row execute function node_media_kind_by_kind();

-- Stored, not an index expression, for the reason the other reversed columns are.
alter table node add column media_kind_reversed smallint generated always as (-media_kind) stored;

create index node_listing_by_type on node (parent_id, kind_rank, media_kind, name, node_id);
create index node_listing_by_type_descending on node (parent_id, kind_rank, media_kind_reversed, name, node_id);
create index node_listing_by_type_name_descending
  on node (parent_id, kind_rank_reversed, media_kind_reversed, name, node_id);
create index node_listing_by_type_descending_name_descending
  on node (parent_id, kind_rank_reversed, media_kind, name, node_id);
