-- A copy shares the blob of its source's current version, so the application still writes no blob.
grant insert (content_type) on node to ${appRole};
grant insert (company_id, node_id, kind_rank, blob_id, size_bytes, author) on version to ${appRole};

-- The trigger writes columns of the file that the application may not. It touches only the file of the new row, which
-- row security has already let through.
alter function version_describes_its_file() security definer;
