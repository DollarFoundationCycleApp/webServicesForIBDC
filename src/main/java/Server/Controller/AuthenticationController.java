package Server.Controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import Server.Model.DatabaseCommunicationContext;

public class AuthenticationController {
    private static final ConcurrentHashMap<String, Session> activeSessions = new ConcurrentHashMap<>();

    /** One sign-in or authenticated request by a user. */
    private record Activity(String userId, Instant time) {}

    // Recent user activity, oldest first. Kept in memory only, so it resets when the server restarts.
    private static final ConcurrentLinkedDeque<Activity> recentActivity = new ConcurrentLinkedDeque<>();
    private static final Duration ACTIVITY_RETENTION = Duration.ofHours(48);

    private static final String MOCK_USER = "admin";
    private static final String MOCK_PASSWORD_HASH = hashPassword("password");

    /** Shortest password accepted when a new account is created. */
    public static final int MIN_PASSWORD_LENGTH = 8;

    /** The account a session token belongs to. */
    public record Session(String userId, String username, boolean isAdmin, String fullName) {
        /** Kept for callers that only know the original three fields. */
        public Session(String userId, String username, boolean isAdmin) {
            this(userId, username, isAdmin, "");
        }

        /** Convenience constructor with the display name before the admin flag. */
        public Session(String userId, String username, String fullName, boolean isAdmin) {
            this(userId, username, isAdmin, fullName);
        }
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
                String storedHash = String.valueOf(user.get("password_hash"));
                if (!hashPassword(password).equalsIgnoreCase(storedHash)) {
                    return null;
                }
                if (Boolean.TRUE.equals(user.get("is_suspended"))) {
                    return "suspended";
                }
                return createSession(String.valueOf(user.get("user_id")), text(user.get("username_or_email")),
                        Boolean.TRUE.equals(user.get("is_admin")), text(user.get("full_name")));
            }
        }

        if (MOCK_USER.equals(identifier) && MOCK_PASSWORD_HASH.equals(hashPassword(password))) {
            return createSession(MOCK_USER, MOCK_USER, true);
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
                String storedHash = String.valueOf(user.get("password_hash"));
                if (!normalizedHash.equalsIgnoreCase(storedHash)) {
                    return null;
                }
                return createSession(String.valueOf(user.get("user_id")), text(user.get("username_or_email")),
                        Boolean.TRUE.equals(user.get("is_admin")), text(user.get("full_name")));
            }
        }

        if (MOCK_USER.equals(identifier) && MOCK_PASSWORD_HASH.equals(normalizedHash)) {
            return createSession(MOCK_USER, MOCK_USER, true);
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
            case CREATED -> new RegisterResult(RegisterStatus.SUCCESS,
                    createSession(userId, cleanUsername, false), "Account created.");
        };
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String createSession(String userId, String username, boolean isAdmin) {
        return createSession(userId, username, isAdmin, "");
    }

    private static String createSession(String userId, String username, boolean isAdmin, String fullName) {
        String sessionId = UUID.randomUUID().toString();
        activeSessions.put(sessionId, new Session(userId, username, isAdmin, fullName));
        recordActivity(userId);
        return sessionId;
    }

    private static void recordActivity(String userId) {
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
    public static Session getSession(String sessionId) {
        return sessionId == null ? null : activeSessions.get(sessionId);
    }

    public static boolean isValidSession(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Session session = activeSessions.get(sessionId);
        if (session == null) {
            return false;
        }
        recordActivity(session.userId());
        return true;
    }

    public static String getUserID(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return null;

        Session session = activeSessions.get(sessionId);
        return session.userId;
    }

    /** True only for sessions that belong to an admin account. */
    public static boolean isAdminSession(String sessionId) {
        Session session = getSession(sessionId);
        return session != null && session.isAdmin();
    }

    public static boolean logout(String sessionId) {
        if (sessionId != null) {
            activeSessions.remove(sessionId);
            return true;
        }
        return false;
    }

    // ---- Username update support (for all accounts) ----
    public static boolean updateUsername(String sessionToken, String newUsername) {
        return updateUsername((DatabaseCommunicationContext) null, sessionToken, newUsername);
    }

    public static boolean updateUsername(DatabaseCommunicationContext db, String sessionToken, String newUsername) {
        AuthenticationController.Session s = getSession(sessionToken);
        if (s == null || newUsername == null || newUsername.trim().isEmpty()) {
            return false;
        }
        String cleaned = newUsername.trim();
        // Only change the session if the database accepted it (e.g. the name is not already taken)
        if (db != null && !db.updateUsername(s.userId(), cleaned)) {
            return false;
        }
        activeSessions.put(sessionToken,
                new AuthenticationController.Session(s.userId(), cleaned, s.isAdmin(), s.fullName()));
        return true;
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

    public static String getUsername(String sessionToken) {
        AuthenticationController.Session s = getSession(sessionToken);
        return s == null ? null : s.username();
    }

    // ---- Full name update support (for all accounts) ----
    public static boolean updateFullName(String sessionToken, String newFullName) {
        return updateFullName((DatabaseCommunicationContext) null, sessionToken, newFullName);
    }

    public static boolean updateFullName(DatabaseCommunicationContext db, String sessionToken, String newFullName) {
        AuthenticationController.Session s = getSession(sessionToken);
        if (s == null || newFullName == null || newFullName.trim().isEmpty()) {
            return false;
        }
        String cleaned = newFullName.trim();
        if (db != null && !db.updateFullName(s.userId(), cleaned)) {
            return false;
        }
        activeSessions.put(sessionToken,
                new AuthenticationController.Session(s.userId(), s.username(), s.isAdmin(), cleaned));
        return true;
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

    public static String getFullName(String sessionToken) {
        AuthenticationController.Session s = getSession(sessionToken);
        return s == null ? null : s.fullName();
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
        AuthenticationController.Session s = getSession(sessionToken);
        if (s == null || db == null || currentPassword == null || newPassword == null
                || newPassword.length() < MIN_PASSWORD_LENGTH) {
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
        activeSessions.entrySet().removeIf(entry ->
                !entry.getKey().equals(sessionToken) && entry.getValue().userId().equals(s.userId()));
        return true;
    }

}
