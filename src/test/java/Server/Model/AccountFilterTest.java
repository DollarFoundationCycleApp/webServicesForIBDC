package Server.Model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The Account Management search and filter condition, checked without a database. */
public class AccountFilterTest {

    @Test
    public void noSearchOrFiltersMatchesEveryAccount() {
        DatabaseCommunicationContext.AccountFilter filter = DatabaseCommunicationContext.accountFilter("", "", "");

        assertEquals(" WHERE 1 = 1", filter.where());
        assertEquals(List.of(), filter.params());
    }

    @Test
    public void searchTextIsOnlyEverAParameter() {
        String attack = "x' OR '1'='1";
        DatabaseCommunicationContext.AccountFilter filter = DatabaseCommunicationContext.accountFilter(attack, "", "");

        assertEquals(" WHERE 1 = 1 AND (username_or_email LIKE ? OR full_name LIKE ? OR email LIKE ?)", filter.where());
        assertFalse(filter.where().contains(attack));
        assertEquals(List.of("%" + attack + "%", "%" + attack + "%", "%" + attack + "%"), filter.params());
    }

    @Test
    public void likeWildcardsInSearchAreMatchedLiterally() {
        assertEquals("50\\%", DatabaseCommunicationContext.escapeLike("50%"));
        assertEquals("a\\_b", DatabaseCommunicationContext.escapeLike("a_b"));
        assertEquals("back\\\\slash", DatabaseCommunicationContext.escapeLike("back\\slash"));
    }

    @Test
    public void rolesAreExclusiveLikeTheRoleColumn() {
        assertEquals(" WHERE 1 = 1 AND is_superadmin = 1",
                DatabaseCommunicationContext.accountFilter("", "superadmin", "").where());
        assertEquals(" WHERE 1 = 1 AND is_admin = 1 AND is_superadmin IS NULL",
                DatabaseCommunicationContext.accountFilter("", "admin", "").where());
        assertEquals(" WHERE 1 = 1 AND is_admin = 0",
                DatabaseCommunicationContext.accountFilter("", "user", "").where());
    }

    @Test
    public void statusFiltersAndUnknownValues() {
        assertEquals(" WHERE 1 = 1 AND is_suspended = 0",
                DatabaseCommunicationContext.accountFilter("", "", "active").where());
        assertEquals(" WHERE 1 = 1 AND is_suspended = 1",
                DatabaseCommunicationContext.accountFilter("", "", "suspended").where());
        // Anything not on the list adds no condition
        assertEquals(" WHERE 1 = 1",
                DatabaseCommunicationContext.accountFilter(null, "owner", "deleted").where());
    }

    /** The role change's safeguards live in the UPDATE itself, so check and change are one statement. */
    @Test
    public void roleUpdateNeverMatchesTheSuperAdminOrTheActingAdmin() {
        assertEquals("UPDATE users SET is_admin = ? WHERE user_id = ? AND user_id <> ? AND is_superadmin IS NULL",
                DatabaseCommunicationContext.UPDATE_ROLE_SQL);
    }

    @Test
    public void searchAndFiltersCombine() {
        DatabaseCommunicationContext.AccountFilter filter =
                DatabaseCommunicationContext.accountFilter("jane", "admin", "active");

        assertEquals(" WHERE 1 = 1 AND (username_or_email LIKE ? OR full_name LIKE ? OR email LIKE ?)"
                + " AND is_admin = 1 AND is_superadmin IS NULL AND is_suspended = 0", filter.where());
        assertEquals(3, filter.params().size());
    }
}
