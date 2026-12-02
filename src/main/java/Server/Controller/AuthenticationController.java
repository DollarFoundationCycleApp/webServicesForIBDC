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

public class AuthenticationController {
    /** One authenticated request by a user. */
    private record Activity(String userId, Instant time) {}

    // Recent user activity, oldest first. Used only for the dashboard's active-user count;
    // it plays no part in authentication. Kept in memory, so it resets when the server restarts.
    private static final ConcurrentLinkedDeque<Activity> recentActivity = new ConcurrentLinkedDeque<>();
    private static final Duration ACTIVITY_RETENTION = Duration.ofHours(48);

    private static final String MOCK_USER = "admin";
    private static final String MOCK_PASSWORD_HASH = hashPassword("password");

    public static final Duration SESSION_LIFETIME = Duration.ofHours(8);
    /** Shortest password accepted when a new account is created. */
    public static final int MIN_PASSWORD_LENGTH = 8;

    /** The account a session token belongs to. */
    public record Session(String userId, String username, boolean isAdmin, boolean isSuperadmin) {
    }

    public enum RegisterStatus {
        SUCCESS,
        INVALID,
        DUPLICATE,
        UNAVAILABLE
    }

    /** Outcome of a create-account attempt. */
    public record RegisterResult(RegisterStatus status, String sessionToken, String message) {
    }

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
     */
    public static String authenticateUser(String username, String password) {
        return authenticateUser(null, username, password);
    }

    /**
     * Credential check used by the mobile app, which sends an already-hashed
     * password (SHA-256 hex) instead of the plaintext.
     *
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

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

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

    /** Note that a signed-in user made a request, for the dashboard's active-user count. */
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

    /** Number of distinct users who signed in or made a request in [from, to). */
    public static long countActiveUsers(Instant from, Instant to) {
        return recentActivity.stream()
                .filter(a -> !a.time().isBefore(from) && a.time().isBefore(to))
                .map(Activity::userId)
                .distinct()
                .count();
    }

    /** Details of the signed-in account, or null for an unknown token. */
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

    public static boolean isValidSession(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return false;
        return db.getSession(sessionId) != null;
    }

    public static String getUserID(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return null;
        Map<String, Object> session = db.getSession(sessionId);
        if (session != null) return text(session.get("user_id"));
        return null;
    }

    /** True only for sessions that belong to an admin account. */
    public static boolean isAdminSession(DatabaseCommunicationContext db, String sessionId) {
        Session session = getSession(db, sessionId);
        return session != null && session.isAdmin();
    }

    public static boolean logout(DatabaseCommunicationContext db, String sessionId) {
        if (db == null || sessionId == null || sessionId.isEmpty()) return false;
        return db.deleteSession(sessionId);
    }

    // ---- Username update support (for all accounts) ----
    public static boolean updateUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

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

    public static boolean updateUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean updateAccountUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean updateAccountUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean updateAccountUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean changeUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean changeUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean changeUsername(String sessionToken, DatabaseCommunicationContext db, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean setUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean setUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean renameUser(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean renameUser(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static boolean updateUserName(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean updateUserName(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        return updateUsername(db, sessionToken, newUsername);
    }

    public static String getUsername(DatabaseCommunicationContext db, String sessionToken) {
        AuthenticationController.Session s = getSession(db, sessionToken);
        if (s == null) {
            return null;
        }
        return s.username();
    }

    // ---- Full name update support (for all accounts) ----
    public static boolean updateFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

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

    public static boolean updateFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean updateAccountFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    public static boolean updateAccountFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean updateAccountFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean changeFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    public static boolean changeFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean changeFullName(String sessionToken, DatabaseCommunicationContext db, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean setFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    public static boolean setFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    public static boolean updateUserFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    public static boolean updateUserFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        return updateFullName(db, sessionToken, newFullName);
    }

    // ---- Password update support (for all accounts) ----

    /**
     * Change the signed-in user's password. The current password must be given,
     * so a hijacked session cannot be used to take over the account. On success
     * every other session for this user is signed out.
     *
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
