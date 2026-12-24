-- A session keeps the plans of the purge's statements and of the foreign-key checks they fire. Plans made while a
-- small folder was removed then served a folder of twenty thousand items several times slower than fresh ones.
alter function purge_item_with_all_below() set plan_cache_mode = force_custom_plan;
