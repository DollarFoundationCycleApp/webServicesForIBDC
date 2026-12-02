package Server.WebPage;

import Server.Model.DatabaseCommunicationContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Page state (Reports filters) must not carry over from one account to the next on the same browser. */
public class WebRequestHandlerTest {

    /** Sessions in memory; no user rows, so only the built-in admin account can sign in. */
    private static class FakeDatabase extends DatabaseCommunicationContext {
        final Map<String, String> sessions = new HashMap<>();

        FakeDatabase() {
            super("", 0, "", "", "");
        }

        @Override
        public Map<String, Object> findUserByUsernameOrEmail(String usernameOrEmail) {
            return null;
        }

        @Override
        public boolean storeSession(String sessionId, String userId, Instant expiresAt) {
            sessions.put(sessionId, userId);
            return true;
        }

        @Override
        public Map<String, Object> getSession(String sessionId) {
            String userId = sessions.get(sessionId);
            if (userId == null) {
                return null;
            }
            Map<String, Object> session = new HashMap<>();
            session.put("user_id", userId);
            session.put("username_or_email", userId);
            session.put("isAdmin", true);
            session.put("isSuperadmin", false);
            return session;
        }

        @Override
        public boolean deleteSession(String sessionId) {
            return sessions.remove(sessionId) != null;
        }
    }

    /** A browser whose servlet session still holds the previous user's Reports filters. */
    private static MockHttpServletRequest browserWithFilters(MockHttpSession pageState) {
        pageState.setAttribute("keyword", "previous user's search");
        pageState.setAttribute("licensePlate", "ABC123");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(pageState);
        return request;
    }

    @Test
    public void logoutDiscardsSavedFilters() {
        MockHttpSession pageState = new MockHttpSession();

        new WebRequestHandler(new FakeDatabase()).logoutJson("token", browserWithFilters(pageState));

        assertTrue(pageState.isInvalid());
    }

    @Test
    public void loginDiscardsFiltersLeftByThePreviousUser() {
        MockHttpSession pageState = new MockHttpSession();

        var response = new WebRequestHandler(new FakeDatabase()).loginJson(
                new WebRequestHandler.LoginRequest("admin", "password"), browserWithFilters(pageState));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(pageState.isInvalid());
    }

    @Test
    public void failedLoginLeavesTheBrowserStateAlone() {
        MockHttpSession pageState = new MockHttpSession();

        var response = new WebRequestHandler(new FakeDatabase()).loginJson(
                new WebRequestHandler.LoginRequest("admin", "wrong-password"), browserWithFilters(pageState));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertFalse(pageState.isInvalid());
    }

    @Test
    public void logoutWithoutAServletSessionStillWorks() {
        var response = new WebRequestHandler(new FakeDatabase()).logoutJson(null, new MockHttpServletRequest());

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }
}
