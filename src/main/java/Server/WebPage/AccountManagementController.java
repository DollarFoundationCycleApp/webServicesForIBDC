package Server.WebPage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import Server.Controller.AuthenticationController;
import Server.Model.DatabaseCommunicationContext;
import Server.Model.UserAccount;

/**
 * Serves the admin-only Account Management page: a paged, read-only list of
 * every account.
 *
 * <p>Kept separate from {@link WebController} so existing pages are untouched.
 * Search, filters, sorting and account actions are not implemented yet.</p>
 */
@Controller
public class AccountManagementController {

    /** Rows per page, matching the Reports page default. */
    static final int PAGE_SIZE = 10;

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
     * Show one page of accounts. Signed-out visitors go to the login page and
     * non-admins to My Incidents, matching the other admin-only pages.
     *
     * @param session session cookie of the visitor
     * @param page requested page number; out-of-range values are clamped
     * @param model view model for the template
     * @return the Account Management view, or a redirect
     */
    @GetMapping("/accounts")
    public String accounts(@CookieValue(value = "SESSION", required = false) String session,
                           @RequestParam(defaultValue = "1") int page,
                           Model model) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        if (user == null) {
            return "redirect:/login";
        }
        if (!user.isAdmin()) {
            return "redirect:/incident";
        }
        addSidebar(user, model);

        // A valid session means the database is reachable, so db is not null here
        long totalUsers = db.countUsers();
        int totalPages = Math.max(1, (int) Math.ceil(totalUsers / (double) PAGE_SIZE));
        int currentPage = Math.min(Math.max(page, 1), totalPages);
        int offset = (currentPage - 1) * PAGE_SIZE;

        List<Map<String, Object>> rows = db.getUserAccounts(PAGE_SIZE, offset);
        boolean loadError = rows == null;
        List<UserAccount> accounts = new ArrayList<>();
        if (!loadError) {
            for (Map<String, Object> row : rows) {
                accounts.add(toAccount(row));
            }
        }

        // "Showing 1–10 of 44"; 0–0 when there is nothing to show
        int rangeFrom = 0;
        int rangeTo = 0;
        if (!accounts.isEmpty()) {
            rangeFrom = offset + 1;
            rangeTo = offset + accounts.size();
        }

        model.addAttribute("accounts", accounts);
        model.addAttribute("loadError", loadError);
        model.addAttribute("totalUsers", totalUsers);
        model.addAttribute("currentPage", currentPage);
        model.addAttribute("totalPages", totalPages);
        model.addAttribute("pageButtons", pageButtons(currentPage, totalPages));
        model.addAttribute("rangeFrom", rangeFrom);
        model.addAttribute("rangeTo", rangeTo);
        return "accountManagementView";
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
