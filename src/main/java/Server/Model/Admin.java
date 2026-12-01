package Server.Model;

import java.util.Collections;
import java.util.List;

/**
 * Administrator account model.
 *
 * <p>An admin inherits the identity fields of {@link User} and carries an
 * administrative role used for elevated operations. These operations are still
 * placeholders; the live web front end performs them through its controllers.</p>
 */
public class Admin extends User {

    /** Role label describing this administrator's privileges. */
    private String adminRole;

    /**
     * Create an administrator account.
     *
     * @param userId stable identifier for the account
     * @param username username chosen at sign-up
     * @param password plain-text password to hash
     */
    public Admin(String userId, String username, String password) {
        super(userId, username, password);
    }

    /**
     * Placeholder for applying an administrative action to an incident.
     *
     * @param incidentId id of the incident to act on
     * @param action action to apply (for example, delete or anonymize)
     * @return true when the action succeeded; currently always false
     */
    public boolean manageIncidents(String incidentId, String action) {
        return false;
    }

    /**
     * Placeholder for listing the reports visible to an administrator.
     *
     * @return reports to display; currently an empty list
     */
    public List<Report> viewReports() {

        return Collections.emptyList();
    }

}
