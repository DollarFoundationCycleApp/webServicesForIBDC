package Server.WebPage;

import Server.Model.UserAccount;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Renders the real accountManagementView template, so template mistakes fail here rather than at runtime. */
public class AccountManagementViewTest {

    private static String render(Map<String, Object> variables) {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);

        MockServletContext servletContext = new MockServletContext();
        MockHttpServletRequest request = new MockHttpServletRequest(servletContext, "GET", "/accounts");
        JakartaServletWebApplication application = JakartaServletWebApplication.buildApplication(servletContext);
        WebContext context = new WebContext(
                application.buildExchange(request, new MockHttpServletResponse()), Locale.US, variables);
        return engine.process("accountManagementView", context);
    }

    private static Map<String, Object> page(List<UserAccount> accounts, long total, int current, int pages,
                                            int from, int to, boolean loadError) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("currentUsername", "superadmin");
        variables.put("currentUserIsAdmin", true);
        variables.put("showNotificationDot", false);
        variables.put("accounts", accounts);
        variables.put("loadError", loadError);
        variables.put("totalUsers", total);
        variables.put("currentPage", current);
        variables.put("totalPages", pages);
        variables.put("pageButtons", AccountManagementController.pageButtons(current, pages));
        variables.put("rangeFrom", from);
        variables.put("rangeTo", to);
        return variables;
    }

    @Test
    public void rendersRowsBadgesRangeAndPaging() {
        List<UserAccount> accounts = List.of(
                new UserAccount("u1", "jsmith", "Jane <b>Smith</b>", "jane@example.com",
                        true, false, false, LocalDate.of(2026, 12, 1)),
                new UserAccount("u2", "alex", null, null, false, false, true, null));

        String html = render(page(accounts, 44, 2, 5, 11, 20, false));

        assertTrue(html.contains("Account Management"));
        assertTrue(html.contains("aria-current=\"page\""));
        assertTrue(html.contains("(44)"));
        // User-supplied text is escaped
        assertTrue(html.contains("Jane &lt;b&gt;Smith&lt;/b&gt;"));
        assertFalse(html.contains("Jane <b>Smith</b>"));
        assertTrue(html.contains("Dec 1, 2026"));
        assertTrue(html.contains("&mdash;"));
        assertTrue(html.contains(">Admin<"));
        assertTrue(html.contains("Suspended"));
        assertTrue(html.contains("href=\"/accounts?page=1\""));
        assertTrue(html.contains("href=\"/accounts?page=3\""));
        // The shared date-range picker is not on this page
        assertFalse(html.contains("date-range"));
        assertFalse(html.contains("calendar.js"));
    }

    @Test
    public void rendersEmptyState() {
        String html = render(page(List.of(), 0, 1, 1, 0, 0, false));

        assertTrue(html.contains("No users found."));
        assertFalse(html.contains("<table"));
        assertFalse(html.contains("Showing"));
    }

    @Test
    public void rendersErrorStateWithRetry() {
        String html = render(page(List.of(), 12, 2, 2, 0, 0, true));

        assertTrue(html.contains("Users could not be loaded."));
        assertTrue(html.contains("href=\"/accounts?page=2\""));
        assertFalse(html.contains("No users found."));
    }
}
