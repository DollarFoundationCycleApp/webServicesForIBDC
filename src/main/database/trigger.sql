-- IBDC Server database triggers
-- Guard the single Superadmin account and record admin, suspension and
-- incident-deletion changes in the log tables. Runs after schema.sql.
--
-- The log triggers read the actor from the session variable @actor_user_id.
-- Callers set it before the change (see DatabaseCommunicationContext.deleteIncident);
-- when it is unset the actor is logged as NULL.

DELIMITER //

-- Block deleting the Superadmin account.
-- Raises SQLSTATE 45000 when the row being deleted has is_superadmin = 1.
CREATE TRIGGER protect_superadmin_delete
BEFORE DELETE ON users FOR EACH ROW
BEGIN
    IF OLD.is_superadmin = 1 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Super Admin cannot be deleted.';
    END IF;
END//

-- Block demoting or suspending the Superadmin account.
-- Raises SQLSTATE 45000 when an update would clear is_superadmin or is_admin,
-- or set is_suspended. Other fields (username, password, etc.) can still change.
CREATE TRIGGER protect_superadmin_update
BEFORE UPDATE ON users FOR EACH ROW
BEGIN
    IF OLD.is_superadmin = 1 
        AND (NEW.is_superadmin IS NULL OR NEW.is_superadmin = 0 OR NEW.is_admin = 0 OR NEW.is_suspended = 1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Super Admin cannot be suspended or demoted.';
    END IF;
END//

-- Log admin and suspension changes to log_user_changes, and sign the user out.
-- Admin granted or removed: logs ADMIN ADDED / ADMIN REMOVED and deletes all of
-- the user's sessions so the new role applies at their next login.
-- Suspended or unsuspended: logs USER SUSPENDED / USER UNSUSPENDED; suspending
-- also deletes all of the user's sessions.
-- Actor: @actor_user_id. Both usernames are saved as they were at the time of the
-- change, alongside the ids, so the log stays readable after renames or deletions.
CREATE TRIGGER log_user_changes
AFTER UPDATE ON users FOR EACH ROW
BEGIN
    -- NULL when no actor was set or the actor is not found. The explicit collation keeps the
    -- session variable comparable with the column whatever the connection's collation is.
    DECLARE actor_name VARCHAR(255) DEFAULT NULL;
    SET actor_name = (SELECT username_or_email FROM users
                      WHERE user_id = CONVERT(@actor_user_id USING utf8mb4) COLLATE utf8mb4_unicode_ci);

    IF NOT (OLD.is_admin <=> NEW.is_admin) THEN
        INSERT INTO log_user_changes (target_user_id, target_username, actor_user_id, actor_username, action)
        VALUES (NEW.user_id, NEW.username_or_email, @actor_user_id, actor_name,
            IF(NEW.is_admin = 1, 'ADMIN ADDED', 'ADMIN REMOVED'));

        DELETE FROM sessions WHERE user_id = NEW.user_id;
    END IF;

    IF NOT (OLD.is_suspended <=> NEW.is_suspended) THEN
        INSERT INTO log_user_changes (target_user_id, target_username, actor_user_id, actor_username, action)
        VALUES (NEW.user_id, NEW.username_or_email, @actor_user_id, actor_name,
            IF(NEW.is_suspended = 1, 'USER SUSPENDED', 'USER UNSUSPENDED'));
        
        IF (NEW.is_suspended = 1) THEN
            DELETE FROM sessions WHERE user_id = NEW.user_id;
        END IF;
    END IF;
END//

-- Log every incident deletion to log_incident_changes as INCIDENT REMOVED.
-- Actor: @actor_user_id. Photos and vehicle rows are removed by ON DELETE CASCADE.
CREATE TRIGGER log_incident_changes
AFTER DELETE ON incidents FOR EACH ROW
BEGIN
    INSERT INTO log_incident_changes (incident_id, actor_user_id, action)
        VALUES (OLD.incident_id, @actor_user_id, 'INCIDENT REMOVED');
END//
DELIMITER ;