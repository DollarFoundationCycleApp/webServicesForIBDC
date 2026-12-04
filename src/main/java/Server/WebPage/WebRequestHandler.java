package Server.WebPage;

import java.time.Duration;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import Server.Controller.AuthenticationController;
import Server.Model.DatabaseCommunicationContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

// Handles the different api request endpoints from the web
@RestController
public class WebRequestHandler {
    private final DatabaseCommunicationContext db; // Database communication context for handling database operations

    public WebRequestHandler(DatabaseCommunicationContext db) {
        this.db = db;
    }

    /**
     * Handles the login request from the web client.
     * @param request The login request containing username/email and password.
     * @param httpRequest The HTTP servlet request for managing session state.
     * @return A ResponseEntity containing the authentication result and user information.
     */
    @PostMapping(value = "/api/login", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> loginJson(@RequestBody LoginRequest request,
                                                         HttpServletRequest httpRequest) {
        String sessionToken = AuthenticationController.authenticateUser(
                db,
                request.usernameOrEmail(),
                request.password()
        );

        if (sessionToken == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of(
                            "authenticated", false,
                            "message", "Invalid credentials"
                    ));
        }
        if (sessionToken.equals("suspended")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of(
                            "authenticated", false,
                            "message", "Account Suspended"
                    ));
        }

        AuthenticationController.Session session = AuthenticationController.getSession(db, sessionToken);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of(
                            "authenticated", false,
                            "message", "Could not start a session. Please try again."
                    ));
        }
        clearPageState(httpRequest);

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, sessionCookie(sessionToken).toString())
                .body(Map.of(
                    "authenticated", true,
                    "userId", session.userId(),
                    "isAdmin", session.isAdmin()
        ));
    }


    /**
     * Handles the registration request from the web client.
     * @param request The registration request containing username, email, password, and confirmation password.
     * @param httpRequest The HTTP servlet request for managing session state.
     * @return A ResponseEntity containing the registration result and user information.
     */
    @PostMapping(value = "/api/register", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> registerJson(@RequestBody RegisterRequest request,
                                                            HttpServletRequest httpRequest) {
        AuthenticationController.RegisterResult result = AuthenticationController.register(
                db,
                request.username(),
                request.email(),
                request.password(),
                request.confirmPassword()
        );

        if (result.status() != AuthenticationController.RegisterStatus.SUCCESS) {
            return ResponseEntity.status(statusFor(result.status()))
                    .body(Map.of(
                            "registered", false,
                            "message", result.message()
                    ));
        }

        AuthenticationController.Session session = AuthenticationController.getSession(db, result.sessionToken());
        if (session == null) {
            // The account exists, so report success but ask the user to sign in themselves
            return ResponseEntity.ok()
                    .body(Map.of(
                            "registered", true,
                            "message", "Account created. Please sign in."
                    ));
        }
        clearPageState(httpRequest);

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, sessionCookie(result.sessionToken()).toString())
                .body(Map.of(
                    "registered", true,
                    "message", result.message(),
                    "userId", session.userId(),
                    "isAdmin", session.isAdmin()
        ));
    }

    /**
     * Maps the registration status to the corresponding HTTP status code.
     * @param status The registration status.
     * @return The corresponding HTTP status code.
     */
    private static HttpStatus statusFor(AuthenticationController.RegisterStatus status) {
        return switch (status) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case DUPLICATE -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case SUCCESS -> HttpStatus.OK;
        };
    }

    /**
     * Discard the servlet session that holds per-browser page state (the Reports
     * search, filters, date range and time window), so the next account signed in
     * on this browser starts clean instead of inheriting the previous user's filters.
     */
    private static void clearPageState(HttpServletRequest httpRequest) {
        HttpSession pageState = httpRequest.getSession(false);
        if (pageState != null) {
            pageState.invalidate();
        }
    }

    /**
     * Creates a session cookie with the given session token.
     * @param sessionToken The session token to be included in the cookie.
     * @return A ResponseCookie representing the session cookie.
     */
    private static ResponseCookie sessionCookie(String sessionToken) {
        return ResponseCookie.from("SESSION", sessionToken)
            .httpOnly(true)
            //.secure(true)
            .path("/")
            .sameSite("Lax")
            .maxAge(AuthenticationController.SESSION_LIFETIME)
            .build();
    }


    /**
     * Handles the logout request from the web client.
     * @param sessionToken The session token from the cookie.
     * @param httpRequest The HTTP servlet request for managing session state.
     * @return A ResponseEntity indicating the logout result.
     */
    @PostMapping(value = "/api/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> logoutJson(
            @CookieValue(value = "SESSION", required = false) String sessionToken,
            HttpServletRequest httpRequest) {

                AuthenticationController.logout(db, sessionToken);
                clearPageState(httpRequest);
                ResponseCookie expCookie = ResponseCookie.from("SESSION", "")
                    .httpOnly(true)
                    //.secure(true)
                    .path("/")
                    .maxAge(0)
                    .build();

                return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, expCookie.toString())
                    .body(Map.of("loggedOut", true));
    }


    public record LoginRequest(String usernameOrEmail, String password) {
    }

    public record RegisterRequest(String username, String email, String password, String confirmPassword) {
    }
}
