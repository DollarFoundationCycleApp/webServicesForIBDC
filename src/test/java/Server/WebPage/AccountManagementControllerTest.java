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
        boolean failAccountCount;
        int lastLimit = -1;
        int lastOffset = -1;
        String lastQuery;
        String lastRole;
        String lastStatus;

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

        /** In-memory stand-in for the SQL search and filters (sorting is left to SQL). */
        private List<Map<String, Object>> matching(String query, String role, String status) {
            List<Map<String, Object>> matches = new ArrayList<>();
            for (Map<String, Object> account : accounts) {
                String text = (account.get("username_or_email") + " " + account.get("full_name") + " "
                        + account.get("email")).toLowerCase();
                boolean admin = Boolean.TRUE.equals(account.get("is_admin"));
                boolean superadmin = Boolean.TRUE.equals(account.get("is_superadmin"));
                boolean suspended = Boolean.TRUE.equals(account.get("is_suspended"));
                if (!query.isEmpty() && !text.contains(query.toLowerCase())) {
                    continue;
                }
                if (role.equals("user") && admin) {
                    continue;
                }
                if (role.equals("admin") && (!admin || superadmin)) {
                    continue;
                }
                if (role.equals("superadmin") && !superadmin) {
                    continue;
                }
                if (status.equals("active") && suspended) {
                    continue;
                }
                if (status.equals("suspended") && !suspended) {
                    continue;
                }
                matches.add(account);
            }
            return matches;
        }

        @Override
        public long countUserAccounts(String query, String role, String status) {
            if (failAccountCount) {
                return -1;
            }
            return matching(query, role, status).size();
        }

        @Override
        public List<Map<String, Object>> getUserAccounts(String query, String role, String status,
                                                         int limit, int offset) {
            lastLimit = limit;
            lastOffset = offset;
            lastQuery = query;
            lastRole = role;
            lastStatus = status;
            if (failAccountQuery) {
                return null;
            }
            List<Map<String, Object>> matches = matching(query, role, status);
            int end = Math.min(offset + limit, matches.size());
            if (offset >= end) {
                return List.of();
            }
            return matches.subList(offset, end);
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
                new AccountManagementController(db).accounts(null, 1, null, null, null, new ExtendedModelMap()));
        assertEquals("redirect:/login",
                new AccountManagementController(db).accounts("unknown-token", 1, null, null, null, new ExtendedModelMap()));
        assertEquals(-1, db.lastLimit);
    }

    @Test
    public void nonAdminIsSentToMyIncidentsWithoutLoadingAccounts() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("user", "user-1", false);
        db.addAccounts(3);

        assertEquals("redirect:/incident",
                new AccountManagementController(db).accounts("user", 1, null, null, null, new ExtendedModelMap()));
        assertEquals(-1, db.lastLimit);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void adminSeesFirstPageWithCountAndRange() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        db.addAccounts(23);
        ExtendedModelMap model = new ExtendedModelMap();

        assertEquals("accountManagementView", new AccountManagementController(db).accounts("admin", 1, null, null, null, model));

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
        controller.accounts("admin", 99, null, null, null, pastEnd);
        assertEquals(3, pastEnd.getAttribute("currentPage"));
        assertEquals(20, db.lastOffset);
        assertEquals(21, pastEnd.getAttribute("rangeFrom"));
        assertEquals(23, pastEnd.getAttribute("rangeTo"));

        ExtendedModelMap beforeStart = new ExtendedModelMap();
        controller.accounts("admin", -5, null, null, null, beforeStart);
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

        new AccountManagementController(db).accounts("admin", 1, null, null, null, model);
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

        assertEquals("accountManagementView", new AccountManagementController(db).accounts("admin", 1, null, null, null, model));

        assertEquals(Boolean.TRUE, model.getAttribute("loadError"));
        assertTrue(((List<UserAccount>) model.getAttribute("accounts")).isEmpty());
        assertEquals(0, model.getAttribute("rangeFrom"));
    }

    @Test
    public void emptyDatabaseHasOnePageAndNoRange() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, null, null, null, model);

        assertEquals(0L, model.getAttribute("totalUsers"));
        assertEquals(1, model.getAttribute("totalPages"));
        assertEquals(0, model.getAttribute("rangeFrom"));
        assertEquals(0, model.getAttribute("rangeTo"));
    }

    /** 12 riders plus one admin and one suspended rider. */
    private static FakeDatabase mixedAccounts() {
        FakeDatabase db = new FakeDatabase();
        db.signIn("admin", "admin", true);
        db.addAccounts(12);
        db.accounts.add(FakeDatabase.row("a1", "boss", "Pat Admin", "pat@example.com",
                true, false, false, null));
        db.accounts.add(FakeDatabase.row("s1", "banned", null, "banned@example.com",
                false, false, true, null));
        return db;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void searchIsTrimmedAndNarrowsTheListAndPaging() {
        FakeDatabase db = mixedAccounts();
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, "  RIDER1  ", null, null, model);

        // rider1, rider10, rider11, rider12
        assertEquals("RIDER1", db.lastQuery);
        assertEquals("RIDER1", model.getAttribute("q"));
        assertEquals(4L, model.getAttribute("matchingUsers"));
        assertEquals(14L, model.getAttribute("totalUsers"));
        assertEquals(1, model.getAttribute("totalPages"));
        assertEquals(4, ((List<UserAccount>) model.getAttribute("accounts")).size());
        assertEquals(Boolean.TRUE, model.getAttribute("searchOrFilterActive"));
    }

    @Test
    public void overlongSearchIsCappedBeforeReachingTheDatabase() {
        FakeDatabase db = mixedAccounts();

        new AccountManagementController(db).accounts("admin", 1, "x".repeat(500), null, null, new ExtendedModelMap());

        assertEquals(AccountManagementController.MAX_QUERY_LENGTH, db.lastQuery.length());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void roleAndStatusFiltersAreApplied() {
        FakeDatabase db = mixedAccounts();
        AccountManagementController controller = new AccountManagementController(db);

        ExtendedModelMap admins = new ExtendedModelMap();
        controller.accounts("admin", 1, null, "admin", null, admins);
        assertEquals("admin", db.lastRole);
        assertEquals(1L, admins.getAttribute("matchingUsers"));
        assertEquals("Pat Admin", ((List<UserAccount>) admins.getAttribute("accounts")).get(0).displayName());
        assertEquals(1, admins.getAttribute("activeFilterCount"));

        ExtendedModelMap suspended = new ExtendedModelMap();
        controller.accounts("admin", 1, null, "user", "suspended", suspended);
        assertEquals("suspended", db.lastStatus);
        assertEquals(1L, suspended.getAttribute("matchingUsers"));
        assertEquals(2, suspended.getAttribute("activeFilterCount"));
    }

    @Test
    public void unknownFilterValuesAreIgnored() {
        FakeDatabase db = mixedAccounts();
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, null, "owner'; DROP TABLE users;--", "deleted", model);

        assertEquals("", db.lastRole);
        assertEquals("", db.lastStatus);
        assertEquals(14L, model.getAttribute("matchingUsers"));
        assertEquals(Boolean.FALSE, model.getAttribute("searchOrFilterActive"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void pageLinksKeepSearchAndFilters() {
        FakeDatabase db = mixedAccounts();
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, "rider", "user", "active", model);

        // 12 active riders: two pages
        Map<Integer, String> pageUrls = (Map<Integer, String>) model.getAttribute("pageUrls");
        assertEquals("/accounts?page=2&q=rider&role=user&status=active", pageUrls.get(2));
        assertEquals("/accounts?page=1&q=rider&role=user&status=active", pageUrls.get(1));
    }

    @Test
    public void pageLinksEncodeSearchTextAndOmitUnusedFilters() {
        assertEquals("/accounts?page=1", AccountManagementController.accountsUrl(1, "", "", ""));
        assertEquals("/accounts?page=3&q=a+b%26c%3Dd&status=suspended",
                AccountManagementController.accountsUrl(3, "a b&c=d", "", "suspended"));
        // A literal "+" must not turn into a space, and braces are plain text
        assertEquals("/accounts?page=1&q=a%2Bb%7Bx%7D",
                AccountManagementController.accountsUrl(1, "a+b{x}", "", ""));
    }

    @Test
    public void noMatchesIsReportedSeparatelyFromAnEmptyDatabase() {
        FakeDatabase db = mixedAccounts();
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, "nobody-has-this-name", null, null, model);

        assertEquals(0L, model.getAttribute("matchingUsers"));
        assertEquals(14L, model.getAttribute("totalUsers"));
        assertEquals(Boolean.TRUE, model.getAttribute("searchOrFilterActive"));
        assertEquals(Boolean.FALSE, model.getAttribute("loadError"));
    }

    @Test
    public void failedCountShowsErrorWithoutQueryingRows() {
        FakeDatabase db = mixedAccounts();
        db.failAccountCount = true;
        ExtendedModelMap model = new ExtendedModelMap();

        new AccountManagementController(db).accounts("admin", 1, null, null, null, model);

        assertEquals(Boolean.TRUE, model.getAttribute("loadError"));
        assertEquals(-1, db.lastLimit);
    }

    @Test
    public void pageButtonsCollapseLongRanges() {
        assertEquals(List.of(1, 2, 3), AccountManagementController.pageButtons(1, 3));
        assertEquals(List.of(1, 2, 3, 4, 5, -1, 20), AccountManagementController.pageButtons(2, 20));
        assertEquals(List.of(1, -1, 9, 10, 11, -1, 20), AccountManagementController.pageButtons(10, 20));
        assertEquals(List.of(1, -1, 16, 17, 18, 19, 20), AccountManagementController.pageButtons(19, 20));
    }
}
