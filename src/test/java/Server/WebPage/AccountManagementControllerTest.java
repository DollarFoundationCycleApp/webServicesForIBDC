package Server.WebPage;

import Server.Model.DatabaseCommunicationContext;
import Server.Model.UserAccount;
import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class AccountManagementControllerTest {

    /** In-memory sessions and accounts, so tests never reach MySQL. */
    private static class FakeDatabase extends DatabaseCommunicationContext {
        final Map<String, Map<String, Object>> sessions = new HashMap<>();
        List<Map<String, Object>> accounts = new ArrayList<>();
        boolean failAccountQuery;
        int lastLimit = -1;
        int lastOffset = -1;

        FakeDatabase() {
            super("", 0, "", "", "");
        }

        void signIn(String token, String userId, boolean admin) {
            Map<String, Object> session = new HashMap<>();
            session.put("user_id", userId);
            session.put("username_or_email", userId);
            session.put("isAdmin", admin);
            session.put("isSuperadmin", false);
            sessions.put(token, session);
        }

        void addAccounts(int count) {
            for (int i = 1; i <= count; i++) {
                accounts.add(row("user-" + i, "rider" + i, null, "rider" + i + "@example.com",
                        false, false, false, Instant.parse("2026-11-01T12:00:00Z")));
            }
        }

        static Map<String, Object> row(String userId, String username, String fullName, String email,
                                       boolean admin, boolean superadmin, boolean suspended, Instant createdAt) {
            Map<String, Object> row = new HashMap<>();
            row.put("user_id", userId);
            row.put("username_or_email", username);
            row.put("full_name", fullName);
            row.put("email", email);
            row.put("is_admin", admin);
            row.put("is_superadmin", superadmin);
            row.put("is_suspended", suspended);
            if (createdAt != null) {
                row.put("created_at", createdAt);
            }
            return row;
        }

        @Override
        public Map<String, Object> getSession(String sessionId) {
            return sessions.get(sessionId);
        }

        @Override
        public long countUsers() {
            return accounts.size();
        }

        @Override
        public List<Map<String, Object>> getUserAccounts(int limit, int offset) {
            lastLimit = limit;
            lastOffset = offset;
            if (failAccountQuery) {
                return null;
            }
            int end = Math.min(offset + limit, accounts.size());
            if (offset >= end) {
                return List.of();
            }
            return accounts.subList(offset, end);
        }

        @Override
        public boolean hasUnreadNotifications(String userId) {
            return false;
        }

        @Override
        public boolean isNotificationDotEnabled(String userId) {
            return true;
        }
    }

    @Test
    public void signedOutVisitorIsSentToLogin() {
        FakeDatabase db = new FakeDatabase();

        assertEquals("redirect:/login",
                new AccountManagementController(db).accounts(null, 1, new ExtendedModelMap()));
        assertEquals("redirect:/login",
                new AccountManagementController(db).accounts("unknown-token", 1, new ExtendedModelMap()));
        assertEquals(-1, db.lastLimit);
    }

    @Test
    public void nonAdminIsSentToMyIncidentsWithoutLoadingAccounts() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("user", "user-1", false);
        db.addAccounts(3);

        assertEquals("redirect:/incident",
                new AccountManagementController(db).accounts("user", 1, new ExtendedModelMap()));
        assertEquals(-1, db.lastLimit);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void adminSeesFirstPageWithCountAndRange() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        db.addAccounts(23);
        ExtendedModelMap model = new ExtendedModelMap();

        assertEquals("accountManagementView", new AccountManagementController(db).accounts("admin", 1, model));

        assertEquals(AccountManagementController.PAGE_SIZE, db.lastLimit);
        assertEquals(0, db.lastOffset);
        assertEquals(10, ((List<UserAccount>) model.getAttribute("accounts")).size());
        assertEquals(23L, model.getAttribute("totalUsers"));
        assertEquals(3, model.getAttribute("totalPages"));
        assertEquals(1, model.getAttribute("rangeFrom"));
        assertEquals(10, model.getAttribute("rangeTo"));
        assertEquals(Boolean.FALSE, model.getAttribute("loadError"));
        assertEquals("admin", model.getAttribute("currentUsername"));
    }

    @Test
    public void pageNumberIsClampedToExistingPages() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        db.addAccounts(23);
        AccountManagementController controller = new AccountManagementController(db);

        ExtendedModelMap pastEnd = new ExtendedModelMap();
        controller.accounts("admin", 99, pastEnd);
        assertEquals(3, pastEnd.getAttribute("currentPage"));
        assertEquals(20, db.lastOffset);
        assertEquals(21, pastEnd.getAttribute("rangeFrom"));
        assertEquals(23, pastEnd.getAttribute("rangeTo"));

        ExtendedModelMap beforeStart = new ExtendedModelMap();
        controller.accounts("admin", -5, beforeStart);
        assertEquals(1, beforeStart.getAttribute("currentPage"));
        assertEquals(0, db.lastOffset);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void rowsShowDisplayNameRoleStatusAndLocalJoinDate() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        // 03:00 UTC on Dec 2 is still Dec 1 in Phoenix (UTC-7)
        db.accounts.add(FakeDatabase.row("u1", "jsmith", "Jane Smith", "jane@example.com",
                true, true, false, Instant.parse("2026-12-02T03:00:00Z")));
        db.accounts.add(FakeDatabase.row("u2", "alex", "  ", null,
                false, false, true, null));
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, model);
        List<UserAccount> accounts = (List<UserAccount>) model.getAttribute("accounts");

        UserAccount superadmin = accounts.get(0);
        assertEquals("Jane Smith", superadmin.displayName());
        assertEquals("JS", superadmin.initials());
        assertEquals("Super Admin", superadmin.roleLabel());
        assertFalse(superadmin.suspended());
        assertEquals(LocalDate.of(2026, 12, 1), superadmin.joinedOn());

        UserAccount suspended = accounts.get(1);
        assertEquals("alex", suspended.displayName());
        assertEquals("A", suspended.initials());
        assertEquals("User", suspended.roleLabel());
        assertTrue(suspended.suspended());
        assertNull(suspended.email());
        assertNull(suspended.joinedOn());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failedQueryShowsErrorInsteadOfEmptyList() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        db.addAccounts(5);
        db.failAccountQuery = true;
        ExtendedModelMap model = new ExtendedModelMap();

        assertEquals("accountManagementView", new AccountManagementController(db).accounts("admin", 1, model));

        assertEquals(Boolean.TRUE, model.getAttribute("loadError"));
        assertTrue(((List<UserAccount>) model.getAttribute("accounts")).isEmpty());
        assertEquals(0, model.getAttribute("rangeFrom"));
    }

    @Test
    public void emptyDatabaseHasOnePageAndNoRange() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, model);

        assertEquals(0L, model.getAttribute("totalUsers"));
        assertEquals(1, model.getAttribute("totalPages"));
        assertEquals(0, model.getAttribute("rangeFrom"));
        assertEquals(0, model.getAttribute("rangeTo"));
    }

    @Test
    public void pageButtonsCollapseLongRanges() {
        assertEquals(List.of(1, 2, 3), AccountManagementController.pageButtons(1, 3));
        assertEquals(List.of(1, 2, 3, 4, 5, -1, 20), AccountManagementController.pageButtons(2, 20));
        assertEquals(List.of(1, -1, 9, 10, 11, -1, 20), AccountManagementController.pageButtons(10, 20));
        assertEquals(List.of(1, -1, 16, 17, 18, 19, 20), AccountManagementController.pageButtons(19, 20));
    }
}
