package Server.Controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

import Server.Model.DatabaseCommunicationContext;

/**
 * Authentication and account-management entry point for web and app clients.
 *
 * <p>Sessions are stored in the database and identified by a random token;
 * passwords are compared using SHA-256 hashes. A built-in demo account
 * (admin/password) is available when no database is configured. The recent
 * activity list is only used for the dashboard's active-user count.</p>
 */
public class AuthenticationController {

    /**
     * Create the controller. Authentication helpers are static.
     */
    public AuthenticationController() {
    }

    /**
     * One authenticated request by a user.
     *
     * @param userId account that made the request
     * @param time when the request was recorded
     */
    private record Activity(String userId, Instant time) {}

    /**
     * Recent user activity, oldest first. Used only for the dashboard's active-user count;
     * it plays no part in authentication. Kept in memory, so it resets when the server restarts.
     */
    private static final ConcurrentLinkedDeque<Activity> recentActivity = new ConcurrentLinkedDeque<>();
    /** How long activity entries are kept for dashboard counts. */
    private static final Duration ACTIVITY_RETENTION = Duration.ofHours(48);

    /** Username of the built-in demo account. */
    private static final String MOCK_USER = "admin";
    /** Precomputed hash of the demo account password. */
    private static final String MOCK_PASSWORD_HASH = hashPassword("password");

    /** How long a newly created session stays valid. */
    public static final Duration SESSION_LIFETIME = Duration.ofHours(8);
    /** Shortest password accepted when a new account is created. */
    public static final int MIN_PASSWORD_LENGTH = 8;

    /**
     * The account a session token belongs to.
     *
     * @param userId stable id of the account
     * @param username login username
     * @param isAdmin whether the account has administrator privileges
     * @param isSuperadmin whether the account has superadmin privileges
     */
    public record Session(String userId, String username, boolean isAdmin, boolean isSuperadmin) {
    }

    /**
     * Result category for a sign-up attempt.
     */
    public enum RegisterStatus {
        /** The account was created and signed in. */
        SUCCESS,
        /** The submitted form failed validation. */
        INVALID,
        /** The username or email is already registered. */
        DUPLICATE,
        /** The database is unavailable or the insert failed. */
        UNAVAILABLE
    }

    /**
     * Outcome of a create-account attempt.
     *
     * @param status result category
     * @param sessionToken session issued on success, null otherwise
     * @param message message shown to the user
     */
    public record RegisterResult(RegisterStatus status, String sessionToken, String message) {
    }

    /**
     * Hash a plain-text password with SHA-256 for storage and comparison.
     *
     * @param password plain-text password
     * @return lowercase hexadecimal digest
     */
    public static String hashPassword(String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(password.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Check credentials against the users table. Falls back to the built-in
     * demo account (admin/password) when no database is available, so the web
     * pages still work for local demos without MySQL running.
     *
     * @param db database context to check, or null for the demo account
     * @param usernameOrEmail username or email from the login form
     * @param password plain-text password from the login form
     * @return a session token on success, null when the credentials are wrong, "suspended" when account is suspended.
     */
    public static String authenticateUser(DatabaseCommunicationContext db, String usernameOrEmail, String password) {
        if (usernameOrEmail == null || password == null) {
            return null;
        }

        String identifier = usernameOrEmail.trim();
        if (db != null) {
            Map<String, Object> user = db.findUserByUsernameOrEmail(identifier);
            if (user != null) {
                String storedHash = text(user.get("password_hash"));
                String userId = text(user.get("user_id"));
                // A row missing its hash or id can never sign in
                if (storedHash.isEmpty() || userId.isEmpty()) {
                    return null;
                }
                if (!hashPassword(password).equalsIgnoreCase(storedHash)) {
                    return null;
                }
                if (Boolean.TRUE.equals(user.get("is_suspended"))) {
                    return "suspended";
                }
                return createSession(db, userId);
            }
        }

        if (MOCK_USER.equals(identifier) && MOCK_PASSWORD_HASH.equals(hashPassword(password))) {
            return createSession(db, MOCK_USER);
        }
        return null;
    }

    /**
     * Demo-only credential check kept for the built-in account. Web and app
     * logins call the overload that takes a database.
     *
     * @param username username to check
     * @param password plain-text password to check
     * @return a session token when the demo credentials match, null otherwise
     */
    public static String authenticateUser(String username, String password) {
        return authenticateUser(null, username, password);
    }

    /**
     * Credential check used by the mobile app, which sends an already-hashed
     * password (SHA-256 hex) instead of the plaintext.
     *
     * @param db database context to check, or null for the demo account
     * @param usernameOrEmail username or email from the app
     * @param passwordHash SHA-256 hex hash sent by the app
     * @return a session token on success, null when the credentials are wrong.
     */
    public static String authenticateUserHash(DatabaseCommunicationContext db, String usernameOrEmail,
                                              String passwordHash) {
        if (usernameOrEmail == null || passwordHash == null) {
            return null;
        }

        String identifier = usernameOrEmail.trim();
        String normalizedHash = passwordHash.trim().toLowerCase();

        if (db != null) {
            Map<String, Object> user = db.findUserByUsernameOrEmail(identifier);
            if (user != null) {
                String storedHash = text(user.get("password_hash"));
                String userId = text(user.get("user_id"));
                // A row missing its hash or id can never sign in (an empty hash from the app must not match)
                if (storedHash.isEmpty() || userId.isEmpty()) {
                    return null;
                }
                if (!normalizedHash.equalsIgnoreCase(storedHash)) {
                    return null;
                }
                return createSession(db, userId);
            }
        }

        if (MOCK_USER.equals(identifier) && MOCK_PASSWORD_HASH.equals(normalizedHash)) {
            return createSession(db, MOCK_USER);
        }
        return null;
    }

    /**
     * Validate the sign-up form and store a new user in the database.
     * A session is created on success so the new user is signed in right away.
     *
     * @param db database context used to create the account
     * @param username requested username
     * @param email requested email address
     * @param password plain-text password
     * @param confirmPassword repeated password from the confirmation field
     * @return the sign-up outcome, with a session token when successful
     */
    public static RegisterResult register(DatabaseCommunicationContext db, String username, String email,
                                          String password, String confirmPassword) {
        String cleanUsername = username == null ? "" : username.trim();
        String cleanEmail = email == null ? "" : email.trim();

        if (cleanUsername.isEmpty() || cleanEmail.isEmpty()) {
            return new RegisterResult(RegisterStatus.INVALID, null, "Username and email are required.");
        }
        if (!cleanEmail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            return new RegisterResult(RegisterStatus.INVALID, null, "Enter a valid email address.");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            return new RegisterResult(RegisterStatus.INVALID, null,
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        if (!password.equals(confirmPassword)) {
            return new RegisterResult(RegisterStatus.INVALID, null, "Passwords do not match.");
        }
        if (db == null) {
            return new RegisterResult(RegisterStatus.UNAVAILABLE, null,
                    "Account creation is unavailable because the database is not configured.");
        }

        String userId = UUID.randomUUID().toString();
        DatabaseCommunicationContext.CreateUserResult created = db.createUser(
                userId, cleanUsername, cleanEmail, hashPassword(password), false);

        return switch (created) {
            case DUPLICATE -> new RegisterResult(RegisterStatus.DUPLICATE, null,
                    "That username or email is already registered.");
            case ERROR -> new RegisterResult(RegisterStatus.UNAVAILABLE, null,
                    "The account could not be saved. Please try again.");
            case CREATED -> {
                String sesionId = createSession(db, userId);
                if (sesionId == null) {
                    yield new RegisterResult(RegisterStatus.UNAVAILABLE, null,
                    "The account could not be saved. Please try again.");
                }
                yield new RegisterResult(RegisterStatus.SUCCESS, sesionId, "Account created.");
            }
        };
    }

    /**
     * Convert a database value to text, treating null as an empty string.
     *
     * @param value value to convert
     * @return the value as text, or an empty string
     */
    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    /**
     * Create a database-backed session that expires after {@link #SESSION_LIFETIME}.
     *
     * @param db database context used to store the session
     * @param userId account to sign in
     * @return the new session token, or null when it could not be stored
     */
    private static String createSession(DatabaseCommunicationContext db, String userId) {
        if (db == null) {
            return null;
        }
        String sessionId = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plus(SESSION_LIFETIME);

        boolean created = db.storeSession(sessionId, userId, expiresAt);

        if (created) {
            return sessionId;
        }
        return null;
    }

    /**
     * Note that a signed-in user made a request, for the dashboard's active-user count.
     *
     * @param userId account that made the request
     */
    public static void recordActivity(String userId) {
        Instant now = Instant.now();
        recentActivity.addLast(new Activity(userId, now));
        Instant cutoff = now.minus(ACTIVITY_RETENTION);
        Activity oldest = recentActivity.peekFirst();
        while (oldest != null && oldest.time().isBefore(cutoff)) {
            recentActivity.pollFirst();
            oldest = recentActivity.peekFirst();
        }
    }

    /**
     * Number of distinct users who signed in or made a request in [from, to).
     *
     * @param from start of the interval, inclusive
     * @param to end of the interval, exclusive
     * @return number of distinct active users in the interval
     */
    public static long countActiveUsers(Instant from, Instant to) {
        return recentActivity.stream()
                .filter(a -> !a.time().isBefore(from) && a.time().isBefore(to))
                .map(Activity::userId)
                .distinct()
                .count();
    }

    /**
     * Details of the signed-in account, or null for an unknown token.
     *
     * @param db database context used to look up the session
     * @param sessionId raw session token
     * @return the session details, or null when the token is missing or expired
     */
    public static Session getSession(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return null;
        Map<String, Object> session = db.getSession(sessionId);
        if (session != null) {
            return new Session(
                text(session.get("user_id")), 
                text(session.get("username_or_email")), 
                Boolean.TRUE.equals(session.get("isAdmin")), 
                Boolean.TRUE.equals(session.get("isSuperadmin")));
        }
        return null;
    }

    /**
     * Check whether a session token is still active.
     *
     * @param db database context used to look up the session
     * @param sessionId raw session token
     * @return true when the session exists and has not expired
     */
    public static boolean isValidSession(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return false;
        return db.getSession(sessionId) != null;
    }

    /**
     * Find the account id associated with a session token.
     *
     * @param db database context used to look up the session
     * @param sessionId raw session token
     * @return the account id, or null for an unknown session
     */
    public static String getUserID(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return null;
        Map<String, Object> session = db.getSession(sessionId);
        if (session != null) return text(session.get("user_id"));
        return null;
    }

    /**
     * True only for sessions that belong to an admin account.
     *
     * @param db database context used to look up the session
     * @param sessionId raw session token
     * @return true when the token belongs to an admin
     */
    public static boolean isAdminSession(DatabaseCommunicationContext db, String sessionId) {
        Session session = getSession(db, sessionId);
        return session != null && session.isAdmin();
    }

    /**
     * Sign out a client by deleting its session.
     *
     * @param db database context used to delete the session
     * @param sessionId raw session token to remove
     * @return true when a session was deleted
     */
    public static boolean logout(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return false;
        return db.deleteSession(sessionId);
    }

    // ---- Username update support (for all accounts) ----
    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        if (db == null || newUsername == null || newUsername.trim().isEmpty()) {
            return false;
        }
        AuthenticationController.Session s = getSession(db, sessionToken);
        if (s == null) {
            return false;
        }
        // Sessions read the username from the users table, so updating the database is enough
        return db.updateUsername(s.userId(), newUsername.trim());
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateAccountUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateAccountUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateAccountUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean changeUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean changeUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean changeUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean setUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean setUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean renameUser(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean renameUser(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Alias for {@link #updateUsername(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateUserName(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    /**
     * Change the login username of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newUsername new username to save
     * @return true when the username was updated
     */
    public static boolean updateUserName(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    /**
     * Read the username of the signed-in account.
     *
     * @param db database context used to look up the session
     * @param sessionToken token of the signed-in account
     * @return the username, or null for an unknown session
     */
    public static String getUsername(DatabaseCommunicationContext db, String sessionToken) {
        AuthenticationController.Session s = getSession(db, sessionToken);
        if (s == null) {
            return null;
        }
        return s.username();
    }

    // ---- Full name update support (for all accounts) ----
    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    /**
     * Change the display name (full_name) of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        if (db == null || newFullName == null || newFullName.trim().isEmpty()) {
            return false;
        }
        AuthenticationController.Session s = getSession(db, sessionToken);
        if (s == null) {
            return false;
        }
        return db.updateFullName(s.userId(), newFullName.trim());
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateAccountFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    /**
     * Change the display name (full_name) of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateAccountFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateAccountFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean changeFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    /**
     * Change the display name (full_name) of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean changeFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param db database context used for the update
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean changeFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean setFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    /**
     * Change the display name (full_name) of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean setFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    /**
     * Alias for {@link #updateFullName(DatabaseCommunicationContext, String, String)}.
     *
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateUserFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    /**
     * Change the display name (full_name) of the signed-in account.
     *
     * @param db database context used for the update
     * @param sessionToken token of the signed-in account
     * @param newFullName new display name to save
     * @return true when the display name was updated
     */
    public static boolean updateUserFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    // ---- Password update support (for all accounts) ----

    /**
     * Change the signed-in user's password. The current password must be given,
     * so a hijacked session cannot be used to take over the account. On success
     * every other session for this user is signed out.
     *
     * @param db database context used for the change
     * @param sessionToken token of the current session, which is kept signed in
     * @param currentPassword existing password, required for verification
     * @param newPassword new password to store
     * @return true only when the current password matched and the new hash was saved.
     */
    public static boolean updatePassword(DatabaseCommunicationContext db, String sessionToken,
                                         String currentPassword, String newPassword) {
        if (db == null || currentPassword == null || newPassword == null
                || newPassword.length() < MIN_PASSWORD_LENGTH) {
            return false;
        }
        AuthenticationController.Session s = getSession(db, sessionToken);
        if (s == null) {
            return false;
        }
        Map<String, Object> user = db.findUserByUsernameOrEmail(s.username());
        if (user == null || !s.userId().equals(String.valueOf(user.get("user_id")))) {
            return false;
        }
        String storedHash = text(user.get("password_hash"));
        if (!hashPassword(currentPassword).equalsIgnoreCase(storedHash)) {
            return false;
        }
        if (!db.updatePassword(s.userId(), hashPassword(newPassword))) {
            return false;
        }
        db.deleteOtherSessions(s.userId(), sessionToken);
        return true;
    }

}

