package Server.Model;

import java.time.LocalDate;

/**
 * Read-only account details shown on the Account Management page.
 *
 * <p>Holds display fields only: no password hash, session or token is ever
 * loaded into this record.</p>
 *
 * @param userId stable account id; used for future row actions, not displayed
 * @param username username chosen at sign-up
 * @param fullName display name from the settings page, or null when not set
 * @param email account email, or null when missing
 * @param admin whether the account has administrator access
 * @param superadmin whether the account is the single Superadmin
 * @param suspended whether the account is suspended and cannot sign in
 * @param joinedOn local date the account was created, or null when unknown
 */
public record UserAccount(
        String userId,
        String username,
        String fullName,
        String email,
        boolean admin,
        boolean superadmin,
        boolean suspended,
        LocalDate joinedOn) {

    /**
     * Name for the first line of the row: the display name when set, otherwise the username.
     *
     * @return the name to display
     */
    public String displayName() {
        if (fullName != null && !fullName.isBlank()) {
            return fullName.trim();
        }
        return username;
    }

    /**
     * Up to two initials for the avatar, taken from {@link #displayName()}.
     *
     * @return uppercase initials, or "?" when there is no name
     */
    public String initials() {
        String name = displayName();
        if (name == null || name.isBlank()) {
            return "?";
        }
        String[] words = name.trim().split("\\s+");
        String first = words[0].substring(0, 1);
        if (words.length == 1) {
            return first.toUpperCase();
        }
        String last = words[words.length - 1].substring(0, 1);
        return (first + last).toUpperCase();
    }

    /**
     * Role shown in the Role column.
     *
     * @return "Super Admin", "Admin" or "User"
     */
    public String roleLabel() {
        if (superadmin) {
            return "Super Admin";
        }
        if (admin) {
            return "Admin";
        }
        return "User";
    }
}
