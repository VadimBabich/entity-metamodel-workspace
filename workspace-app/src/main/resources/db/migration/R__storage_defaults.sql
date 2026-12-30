-- Runs again when a setting changes, because Flyway computes the checksum after it has filled in the placeholders.
update storage_default
set company_bytes = pg_size_bytes('${companyStorageDefault}'),
    user_bytes = pg_size_bytes('${userStorageDefault}');
