package Server.Model;

import Server.Controller.AuthenticationController;

/**
 * Base account model for a registered user.
 *
 * <p>Passwords are never kept in plain text: the constructor hashes the supplied
 * password with {@link AuthenticationController#hashPassword(String)}. Live
 * authentication is handled by {@link AuthenticationController}; this class is
 * the simple account model used by the rest of the application.</p>
 */
public class User {

    /** Stable identifier assigned by the mobile app or at sign-up. */
    private String userId;
    /** Username chosen at sign-up; the login form also accepts the account email. */
    private String username;
    /** SHA-256 hash of the account password. */
    private String passwordHash;

    /**
     * Create a user and hash the supplied plain-text password.
     *
     * @param userId stable identifier for the account
     * @param username username chosen at sign-up
     * @param password plain-text password to hash; it is never stored as given
     */
    public User(String userId, String username, String password) {
        this.userId = userId;
        this.username = username;
        this.passwordHash = AuthenticationController.hashPassword(password);
    }

    /**
     * Placeholder for credentials validation on this model.
     *
     * <p>Authentication is performed by {@link AuthenticationController}; this
     * stub always reports failure and is kept for the account model API.</p>
     *
     * @param Username username or email to check
     * @param Password plain-text password to check
     * @return true when the credentials match this account, false otherwise
     */
    public boolean login(String Username, String Password) {
        return false;
    }

}
