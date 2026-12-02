-- Delete all data from every table in schema.sql and reset the auto-increment
-- counters. The tables themselves are kept.
-- Development use only: this also removes the Superadmin (TRUNCATE does not fire
-- the protect_superadmin_delete trigger), so run seed.sh again afterwards.

USE IBDCServer_db;

-- 1. Temporarily disable foreign key checks
SET FOREIGN_KEY_CHECKS = 0;

-- 2. Truncate all tables to clear data and reset auto-increment counters
TRUNCATE TABLE sessions;
TRUNCATE TABLE users;
TRUNCATE TABLE offender_vehicles;
TRUNCATE TABLE incident_photos;
TRUNCATE TABLE incidents;
TRUNCATE TABLE vehicle_models;
TRUNCATE TABLE vehicle_makes;
TRUNCATE TABLE notifications;
TRUNCATE TABLE log_user_changes;
TRUNCATE TABLE log_incident_changes;

-- 3. Re-enable foreign key checks
SET FOREIGN_KEY_CHECKS = 1;