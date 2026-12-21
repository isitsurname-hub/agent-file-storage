\getenv runtime_secret DB_PASSWORD
\getenv migrator_secret MIGRATOR_PASSWORD
CREATE ROLE storage_migrator LOGIN PASSWORD :'migrator_secret';
CREATE ROLE storage_runtime LOGIN PASSWORD :'runtime_secret';
REVOKE ALL ON DATABASE environment_test FROM PUBLIC;
GRANT CONNECT ON DATABASE environment_test TO storage_runtime, storage_migrator;
GRANT USAGE, CREATE ON SCHEMA public TO storage_migrator;
GRANT USAGE ON SCHEMA public TO storage_runtime;
ALTER ROLE storage_runtime SET lock_timeout = '2s';
ALTER ROLE storage_runtime SET statement_timeout = '5s';
