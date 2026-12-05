package Server.WebPage;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import Server.Controller.AuthenticationController;
import Server.Model.DatabaseCommunicationContext;
import Server.Model.UserAccount;

/**
 * Serves the admin-only Account Management page: a paged, read-only list of
 * every account.
 *
 * <p>Kept separate from {@link WebController} so existing pages are untouched.
 * The list is sorted by name A to Z and supports search and role/status filters.
 * Admins can change other accounts between User and Admin, and suspend or restore
 * them; the Super Admin and the admin's own account are never changed.</p>
 */
@Controller
public class AccountManagementController {

    /** Rows per page, matching the Reports page default. */
    static final int PAGE_SIZE = 10;

    /** Longest search text accepted; longer input is cut to this length. */
    static final int MAX_QUERY_LENGTH = 100;

    /** Role filter values the page accepts; anything else means every role. */
    static final Set<String> ROLES = Set.of("user", "admin", "superadmin");

    /** Status filter values the page accepts; anything else means every status. */
    static final Set<String> STATUSES = Set.of("active", "suspended");

    /** Roles an admin may assign with Change role. Super Admin is never assignable. */
    static final Set<String> ASSIGNABLE_ROLES = Set.of("user", "admin");

    /** Local time zone used to show the date each account was created. */
    @Value("${app.time-zone:America/Phoenix}")
    private ZoneId timeZone = ZoneId.of("America/Phoenix");

    private final DatabaseCommunicationContext db;

    /**
     * Create the controller with the shared database context.
     *
     * @param db database context; may be null when no database is configured
     */
    public AccountManagementController(DatabaseCommunicationContext db) {
        this.db = db;
    }

    /**
     * Show one page of accounts, sorted by name A to Z, optionally narrowed by a
     * search and role/status filters. Signed-out visitors go to the login page and
     * non-admins to My Incidents, matching the other admin-only pages.
     *
     * @param session session cookie of the visitor
     * @param page requested page number; out-of-range values are clamped
     * @param q search text for username, display name or email; trimmed and length-capped
     * @param role role filter ("user", "admin", "superadmin"); other values are ignored
     * @param status status filter ("active", "suspended"); other values are ignored
     * @param model view model for the template
     * @return the Account Management view, or a redirect
     */
    @GetMapping("/accounts")
    public String accounts(@CookieValue(value = "SESSION", required = false) String session,
                           @RequestParam(defaultValue = "1") int page,
                           @RequestParam(required = false) String q,
                           @RequestParam(required = false) String role,
                           @RequestParam(required = false) String status,
                           Model model) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        if (user == null) {
            return "redirect:/login";
        }
        if (!user.isAdmin()) {
            return "redirect:/incident";
        }
        addSidebar(user, model);

        String query = cleanQuery(q);
        String roleFilter = allowed(role, ROLES);
        String statusFilter = allowed(status, STATUSES);

        // A valid session means the database is reachable, so db is not null here
        long totalUsers = db.countUsers();
        long matchingUsers = db.countUserAccounts(query, roleFilter, statusFilter);
        boolean loadError = matchingUsers < 0;
        if (loadError) {
            matchingUsers = 0;
        }
        int totalPages = Math.max(1, (int) Math.ceil(matchingUsers / (double) PAGE_SIZE));
        int currentPage = Math.min(Math.max(page, 1), totalPages);
        int offset = (currentPage - 1) * PAGE_SIZE;

        List<UserAccount> accounts = new ArrayList<>();
        if (!loadError) {
            List<Map<String, Object>> rows = db.getUserAccounts(query, roleFilter, statusFilter, PAGE_SIZE, offset);
            if (rows == null) {
                loadError = true;
            } else {
                for (Map<String, Object> row : rows) {
                    accounts.add(toAccount(row));
                }
            }
        }

        // "Showing 1–10 of 44"; 0–0 when there is nothing to show
        int rangeFrom = 0;
        int rangeTo = 0;
        if (!accounts.isEmpty()) {
            rangeFrom = offset + 1;
            rangeTo = offset + accounts.size();
        }

        List<Integer> buttons = pageButtons(currentPage, totalPages);
        // Every link the page needs, each keeping the current search and filters
        Map<Integer, String> pageUrls = new HashMap<>();
        for (int p = Math.max(1, currentPage - 1); p <= Math.min(totalPages, currentPage + 1); p++) {
            pageUrls.put(p, accountsUrl(p, query, roleFilter, statusFilter));
        }
        for (Integer p : buttons) {
            if (p > 0) {
                pageUrls.put(p, accountsUrl(p, query, roleFilter, statusFilter));
            }
        }

        // Rows whose actions are enabled; the rest show them disabled with the reason
        Set<String> manageable = new HashSet<>();
        for (UserAccount account : accounts) {
            if (canManage(user.userId(), account)) {
                manageable.add(account.userId());
            }
        }

        model.addAttribute("accounts", accounts);
        model.addAttribute("currentUserId", user.userId());
        model.addAttribute("manageable", manageable);
        model.addAttribute("loadError", loadError);
        model.addAttribute("totalUsers", totalUsers);
        model.addAttribute("matchingUsers", matchingUsers);
        model.addAttribute("q", query);
        model.addAttribute("role", roleFilter);
        model.addAttribute("status", statusFilter);
        model.addAttribute("searchOrFilterActive",
                !query.isEmpty() || !roleFilter.isEmpty() || !statusFilter.isEmpty());
        model.addAttribute("activeFilterCount", activeFilterCount(roleFilter, statusFilter));
        model.addAttribute("currentPage", currentPage);
        model.addAttribute("totalPages", totalPages);
        model.addAttribute("pageButtons", buttons);
        model.addAttribute("pageUrls", pageUrls);
        model.addAttribute("rangeFrom", rangeFrom);
        model.addAttribute("rangeTo", rangeTo);
        return "accountManagementView";
    }

    /**
     * Change an account's role between User and Admin, then return to the same list
     * page with a result message. Admin-only; an admin cannot change their own role,
     * and the Super Admin's role can never be changed (enforced in the database update).
     *
     * @param session session cookie of the acting admin
     * @param userId account to change
     * @param newRole "user" or "admin"
     * @param page list page to return to
     * @param q search to return to
     * @param role role filter to return to
     * @param status status filter to return to
     * @return a redirect to the list, or to login / My Incidents for non-admins
     */
    @PostMapping("/accounts/{userId}/role")
    public String changeRole(@CookieValue(value = "SESSION", required = false) String session,
                             @PathVariable String userId,
                             @RequestParam(required = false) String newRole,
                             @RequestParam(defaultValue = "1") int page,
                             @RequestParam(required = false) String q,
                             @RequestParam(required = false) String role,
                             @RequestParam(required = false) String status) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        if (user == null) {
            return "redirect:/login";
        }
        if (!user.isAdmin()) {
            return "redirect:/incident";
        }

        String result;
        String assignedRole = allowed(newRole, ASSIGNABLE_ROLES);
        if (assignedRole.isEmpty()) {
            result = "role-invalid";
        } else if (userId.equals(user.userId())) {
            result = "role-self";
        } else {
            DatabaseCommunicationContext.AccountChangeResult change =
                    db.updateUserRole(user.userId(), userId, assignedRole.equals("admin"));
            if (change == DatabaseCommunicationContext.AccountChangeResult.CHANGED) {
                result = "role-updated";
            } else if (change == DatabaseCommunicationContext.AccountChangeResult.REFUSED) {
                result = "role-refused";
            } else {
                result = "role-error";
            }
        }

        String back = accountsUrl(Math.max(page, 1), cleanQuery(q), allowed(role, ROLES), allowed(status, STATUSES));
        return "redirect:" + back + "&result=" + result;
    }

    /**
     * Suspend an account, or restore a suspended one, then return to the same list
     * page with a result message. Admin-only; an admin cannot suspend themselves, and
     * the Super Admin can never be suspended (enforced in the database update). A
     * suspended account cannot sign in and is signed out everywhere.
     *
     * @param session session cookie of the acting admin
     * @param userId account to change
     * @param suspend "true" to suspend, "false" to restore access
     * @param page list page to return to
     * @param q search to return to
     * @param role role filter to return to
     * @param status status filter to return to
     * @return a redirect to the list, or to login / My Incidents for non-admins
     */
    @PostMapping("/accounts/{userId}/suspension")
    public String changeSuspension(@CookieValue(value = "SESSION", required = false) String session,
                                   @PathVariable String userId,
                                   @RequestParam(required = false) String suspend,
                                   @RequestParam(defaultValue = "1") int page,
                                   @RequestParam(required = false) String q,
                                   @RequestParam(required = false) String role,
                                   @RequestParam(required = false) String status) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        if (user == null) {
            return "redirect:/login";
        }
        if (!user.isAdmin()) {
            return "redirect:/incident";
        }

        String result;
        if (!"true".equals(suspend) && !"false".equals(suspend)) {
            result = "suspend-invalid";
        } else if (userId.equals(user.userId())) {
            result = "suspend-self";
        } else {
            boolean suspending = "true".equals(suspend);
            DatabaseCommunicationContext.AccountChangeResult change =
                    db.updateUserSuspended(user.userId(), userId, suspending);
            if (change == DatabaseCommunicationContext.AccountChangeResult.CHANGED) {
                if (suspending) {
                    result = "suspended";
                } else {
                    result = "unsuspended";
                }
            } else if (change == DatabaseCommunicationContext.AccountChangeResult.REFUSED) {
                result = "suspend-refused";
            } else {
                result = "suspend-error";
            }
        }

        String back = accountsUrl(Math.max(page, 1), cleanQuery(q), allowed(role, ROLES), allowed(status, STATUSES));
        return "redirect:" + back + "&result=" + result;
    }

    /**
     * Whether Change role and Suspend are offered for an account in the list: never
     * for the Super Admin, and never for the signed-in admin's own account. The
     * server enforces the same rules when a change is submitted.
     *
     * @param currentUserId id of the signed-in admin
     * @param account account in the row
     * @return true when the row's actions are enabled
     */
    public static boolean canManage(String currentUserId, UserAccount account) {
        return !account.superadmin() && !account.userId().equals(currentUserId);
    }

    /** Trim the search text and cap its length; null becomes empty. */
    static String cleanQuery(String q) {
        if (q == null) {
            return "";
        }
        String trimmed = q.trim();
        if (trimmed.length() > MAX_QUERY_LENGTH) {
            return trimmed.substring(0, MAX_QUERY_LENGTH);
        }
        return trimmed;
    }

    /** The value when it is one of the allowed options, otherwise empty (no filter). */
    static String allowed(String value, Set<String> options) {
        if (value != null && options.contains(value)) {
            return value;
        }
        return "";
    }

    /** Number of filters in use, shown on the Filter button. Search is not counted. */
    private static int activeFilterCount(String role, String status) {
        int count = 0;
        if (!role.isEmpty()) {
            count++;
        }
        if (!status.isEmpty()) {
            count++;
        }
        return count;
    }

    /**
     * Link to one page of the list, keeping only the search and filters that are set.
     * Values are form-encoded, the way the server decodes query strings, so "+", "&"
     * and other symbols in a search survive the round trip.
     */
    static String accountsUrl(int page, String query, String role, String status) {
        StringBuilder url = new StringBuilder("/accounts?page=").append(page);
        if (!query.isEmpty()) {
            url.append("&q=").append(URLEncoder.encode(query, StandardCharsets.UTF_8));
        }
        if (!role.isEmpty()) {
            url.append("&role=").append(URLEncoder.encode(role, StandardCharsets.UTF_8));
        }
        if (!status.isEmpty()) {
            url.append("&status=").append(URLEncoder.encode(status, StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    /**
     * Fill in the values the sidebar footer and Settings dot need. Mirrors
     * {@code WebController.addCurrentUser}, which only applies to that controller's pages.
     */
    private void addSidebar(AuthenticationController.Session user, Model model) {
        model.addAttribute("currentUsername", user.username());
        model.addAttribute("currentUserIsAdmin", user.isAdmin());
        // Feeds the dashboard's active-user count only; not used for authentication
        AuthenticationController.recordActivity(user.userId());

        boolean showDot = db.hasUnreadNotifications(user.userId()) && db.isNotificationDotEnabled(user.userId());
        model.addAttribute("showNotificationDot", showDot);
    }

    /** Convert a database row from {@code getUserAccounts} into a display record. */
    private UserAccount toAccount(Map<String, Object> row) {
        LocalDate joinedOn = null;
        Object createdAt = row.get("created_at");
        if (createdAt instanceof Instant instant) {
            joinedOn = instant.atZone(timeZone).toLocalDate();
        }
        return new UserAccount(
                text(row.get("user_id")),
                text(row.get("username_or_email")),
                (String) row.get("full_name"),
                (String) row.get("email"),
                Boolean.TRUE.equals(row.get("is_admin")),
                Boolean.TRUE.equals(row.get("is_superadmin")),
                Boolean.TRUE.equals(row.get("is_suspended")),
                joinedOn);
    }

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString();
    }

    /**
     * Page numbers to show, with -1 marking a gap: every page up to 7 pages,
     * otherwise the first, last and pages around the current one.
     */
    static List<Integer> pageButtons(int current, int total) {
        List<Integer> buttons = new ArrayList<>();
        if (total <= 7) {
            for (int i = 1; i <= total; i++) {
                buttons.add(i);
            }
            return buttons;
        }
        int start = Math.max(2, current - 1);
        int end = Math.min(total - 1, current + 1);
        if (current <= 4) {
            start = 2;
            end = 5;
        } else if (current >= total - 3) {
            start = total - 4;
            end = total - 1;
        }
        buttons.add(1);
        if (start > 2) {
            buttons.add(-1);
        }
        for (int i = start; i <= end; i++) {
            buttons.add(i);
        }
        if (end < total - 1) {
            buttons.add(-1);
        }
        buttons.add(total);
        return buttons;
    }
}
