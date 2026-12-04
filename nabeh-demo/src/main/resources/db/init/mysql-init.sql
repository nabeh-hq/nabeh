-- Runs as root before the application starts (Compose entrypoint or Testcontainers init).
CREATE USER IF NOT EXISTS 'nabeh_migrator'@'%' IDENTIFIED BY 'nabeh_migrator';
CREATE USER IF NOT EXISTS 'nabeh_reader'@'%' IDENTIFIED BY 'nabeh_reader';
GRANT ALL PRIVILEGES ON retail_demo.* TO 'nabeh_migrator'@'%' WITH GRANT OPTION;
-- Schema-level SELECT covers tables Liquibase creates later, and lets the reader connect before those tables exist.
GRANT SELECT ON retail_demo.* TO 'nabeh_reader'@'%';
FLUSH PRIVILEGES;
