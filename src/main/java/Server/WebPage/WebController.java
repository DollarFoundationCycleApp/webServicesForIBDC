package Server.WebPage;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

import Server.Controller.AuthenticationController;
import Server.Model.DatabaseCommunicationContext;
import Server.Model.Incident;
import Server.Model.LocationModel;
import jakarta.servlet.http.HttpSession;
import tools.jackson.databind.json.JsonMapper;

@Controller
public class WebController {

    @Value("${map.style-url:}")
    private String mapStyleUrl;

    @Value("${map.center-lat:0}")
    private double mapCenterLat;

    @Value("${map.center-lon:0}")
    private double mapCenterLon;

    @Value("${map.zoom:12}")
    private double mapZoom;

    // Local time zone of the service area: incident times are converted to it, and "today",
    // "this week" etc. follow its calendar. Sample incident times are already written in it.
    @Value("${app.time-zone:America/Phoenix}")
    private ZoneId timeZone = ZoneId.of("America/Phoenix");

    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("MM/dd/yyyy h:mm a");
    private static final DateTimeFormatter TIME_INPUT = DateTimeFormatter.ofPattern("HH:mm");

    // Matches the textarea's maxlength; fits in the TEXT column even at 4 bytes per character
    private static final int MAX_ADDITIONAL_COMMENTS_LENGTH = 5000;

    private final DatabaseCommunicationContext db;

    public WebController(DatabaseCommunicationContext db) {
        this.db = db;
        
        // Load sample vehicle makes and models into the database
        if (db != null) {
            for (Incident sample : SAMPLE_INCIDENTS) {
                db.storeVehicleMake(sample.vehicleMake());
                db.storeVehicleModel(sample.vehicleMake(), sample.vehicleModel());
            }
        }
    }
    
    // Load sample incidents from JSON file
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final List<Incident> SAMPLE_INCIDENTS = loadSampleIncidents();

    private record SampleFile(List<Incident> incidents) {}

    private static List<Incident> loadSampleIncidents() {
        try {
            List<Incident> incidents = MAPPER.readValue(
                    new ClassPathResource("/SampleIncidents.json").getInputStream(), SampleFile.class).incidents();
            return incidents.stream()
                    .map(incident -> new Incident(
                            incident.incidentId(),
                            incident.latitude(),
                            incident.longitude(),
                            LocationModel.nearestCity(incident.latitude(), incident.longitude()),
                            incident.licensePlate(),
                            incident.imageId(),
                            incident.injurySeverity(),
                            incident.driverPresent(),
                            incident.driverInformation(),
                            incident.additionalComments(),
                            incident.vehicleMake(),
                            incident.vehicleModel(),
                            incident.vehicleColor(),
                            incident.vehicleYear(),
                            incident.createdTime(),
                            incident.hideInfo(),
                            incident.extraComment()))
                    .toList();
        } catch (Exception e) {
            throw new RuntimeException("Failed to load sample incidents", e);
        }
    }

    /**
     * Make the signed-in account available to every page so the sidebar can
     * show the username and whether the account is an admin.
     */
    @ModelAttribute
    public void addCurrentUser(@CookieValue(value = "SESSION", required = false) String session, Model model) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        model.addAttribute("currentUsername", user != null ? user.username() : "");
        String currentFullName = "";
        if (user != null && db != null) {
            currentFullName = db.getFullName(user.userId());
        }
        model.addAttribute("currentFullName", currentFullName);
        model.addAttribute("currentUserIsAdmin", user != null && user.isAdmin());
        if (user != null) {
            // Feeds the dashboard's active-user count only; not used for authentication
            AuthenticationController.recordActivity(user.userId());
        }

        boolean hasUnreadNotifications = false;
        boolean notificationDotEnabled = true;
        if (user != null && db != null) {
            hasUnreadNotifications = db.hasUnreadNotifications(user.userId());
            notificationDotEnabled = db.isNotificationDotEnabled(user.userId());
        }
        if (user != null && user.isAdmin() && !UNREAD_BUG_REPORTS.isEmpty()) {
            hasUnreadNotifications = true;
            if (db == null) {
                notificationDotEnabled = true;
            }
        }
        model.addAttribute("hasUnreadNotifications", hasUnreadNotifications);
        model.addAttribute("notificationDotEnabled", notificationDotEnabled);
        model.addAttribute("showNotificationDot", hasUnreadNotifications && notificationDotEnabled);
    }

    /**
     * Merge the sample incidents with those stored in the database. Database
     * incidents replace any sample sharing the same id and add new ones, so the
     * pages gradually fill out with real data as reports arrive. The ids that
     * came from the database are tracked so they can be managed (deleted).
     */
    private IncidentData loadIncidentData() {
        Map<String, Incident> merged = new LinkedHashMap<>();
        Map<String, String> owners = new HashMap<>();
        for (Incident sample : SAMPLE_INCIDENTS) {
            merged.put(sample.incidentId(), sample);
        }

        Set<String> databaseIds = new HashSet<>();
        if (db != null) {
            for (Map<String, Object> row : db.getAllIncidents(500, 0)) {
                // Latitude and longitude are nullable in the schema; an incident without a GPS fix cannot be shown
                if (row.get("latitude") == null || row.get("longitude") == null) {
                    System.err.println("Skipping incident " + row.get("incident_id") + ": no coordinates");
                    continue;
                }
                Incident incident = toIncident(row);
                merged.put(incident.incidentId(), incident);
                databaseIds.add(incident.incidentId());
                if (row.get("user_id") != null) {
                    owners.put(incident.incidentId(), row.get("user_id").toString());
                }
            }
        }
        return new IncidentData(new ArrayList<>(merged.values()), databaseIds, owners);
    }

    private record IncidentData(List<Incident> incidents, Set<String> databaseIds,
                                Map<String, String> owners) {
    }

    /**
     * The incidents an account is allowed to browse: admins see everything,
     * everyone else sees only the incidents they reported. Sample incidents
     * have no owner, so they stay admin-only. Newest first.
     */
    private static List<Incident> reportedBy(DatabaseCommunicationContext db, String session, IncidentData data) {
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        if (user == null) {
            return List.of();
        }
        if (user.isAdmin()) {
            return newestFirst(data.incidents());
        }

        String userId = user.userId();
        return newestFirst(data.incidents().stream()
                .filter(incident -> userId != null && userId.equals(data.owners().get(incident.incidentId())))
                .toList());
    }

    /** Look up an incident the account is allowed to see, or fail with 404. */
    private static Incident findVisibleIncident(DatabaseCommunicationContext db, String session, IncidentData data, String id) {
        return reportedBy(db, session, data).stream()
                .filter(incident -> incident.incidentId().equals(id))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static List<Incident> newestFirst(List<Incident> incidents) {
        return incidents.stream()
                .sorted(Comparator.comparing(Incident::createdTime).reversed())
                .toList();
    }

    // Private fields are masked for everyone but admins
    private static List<Incident> visibleTo(DatabaseCommunicationContext db, String session, List<Incident> incidents) {
        if (AuthenticationController.isAdminSession(db, session)) {
            return incidents;
        }
        return incidents.stream().map(incident -> Incident.hideInfo(incident)).toList();
    }

    private static Incident findIncident(IncidentData data, String id) {
        return data.incidents().stream()
                .filter(i -> i.incidentId().equals(id))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private Incident toIncident(Map<String, Object> row) {
        long incidentId = ((Number) row.get("incident_id")).longValue();
        long timestampMs = ((Number) row.get("timestamp_ms")).longValue();
        return new Incident(
                String.valueOf(incidentId),
                ((Number) row.get("latitude")).doubleValue(),
                ((Number) row.get("longitude")).doubleValue(),
                text(row.get("location")),
                text(row.get("license_plate")),
                "incident-" + incidentId,
                "Unknown",
                false,
                "",
                "",
                text(row.get("vehicle_make")),
                text(row.get("vehicle_model")),
                text(row.get("vehicle_color")),
                0,
                LocalDateTime.ofInstant(Instant.ofEpochMilli(timestampMs), timeZone),
                Boolean.TRUE.equals(row.get("is_anonymized")),
                text(row.get("additional_comments")));
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    @GetMapping({"/", "/login"})
    public String login(@CookieValue(value = "SESSION", required = false) String session) {
        if (AuthenticationController.isValidSession(db, session)) {
            return AuthenticationController.isAdminSession(db, session) ? "redirect:/dashboard" : "redirect:/incident";
        }
        return "loginView"; }

    @GetMapping({"/register"})
    public String register(@CookieValue(value = "SESSION", required = false) String session) {
        if (AuthenticationController.isValidSession(db, session)) {
            return AuthenticationController.isAdminSession(db, session) ? "redirect:/dashboard" : "redirect:/incident";
        }
        return "registerView"; }

    @GetMapping({"/dashboard"})
    public String dashboard(@CookieValue(value = "SESSION", required = false) String session, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (!AuthenticationController.isAdminSession(db, session)) {
            return "redirect:/incident";
        }
        List<Incident> incidents = visibleTo(db, session, newestFirst(loadIncidentData().incidents()));
        model.addAttribute("incidents", incidents);

        // Incident % change for each period so far compared to the whole period before it.
        // Periods follow the local calendar, so "today" turns over at local midnight.
        // The current period stops at now, so incidents dated in the future are not counted.
        LocalDateTime now = LocalDateTime.now(timeZone);
        List<Map<String, Object>> incidentTrends = new ArrayList<>();
        for (Period p : Period.values()) {
            LocalDateTime currentStart = p.start(now);
            LocalDateTime previousStart = p.shift(currentStart, -1);
            long currentCount = countBetween(incidents, currentStart, now);
            long previousCount = countBetween(incidents, previousStart, currentStart);
            incidentTrends.add(trend(p.label, currentCount, previousCount, p.unit));
        }
        model.addAttribute("incidentCount", incidents.size());
        model.addAttribute("incidentTrends", incidentTrends);

        long userCount = 0;
        if (db != null) {
            userCount = db.countUsers();
        }
        model.addAttribute("userCount", userCount);

        // Distinct users active in the last 24 hours, compared with the 24 hours before that
        Instant nowInstant = Instant.now();
        Instant dayAgo = nowInstant.minus(Duration.ofHours(24));
        Instant twoDaysAgo = nowInstant.minus(Duration.ofHours(48));
        long activeUsers = AuthenticationController.countActiveUsers(dayAgo, nowInstant.plusSeconds(1));
        long previousActiveUsers = AuthenticationController.countActiveUsers(twoDaysAgo, dayAgo);
        model.addAttribute("activeUserCount", activeUsers);
        model.addAttribute("activeUserTrend", trend("", activeUsers, previousActiveUsers, "24hrs"));
        return "dashboardView";
    }

    /** Label, "↑ 12%" style text, and up/down direction comparing a count with the previous period's. */
    private static Map<String, Object> trend(String label, long currentCount, long previousCount, String unit) {
        String text;
        String direction;
        if (previousCount == 0 && currentCount == 0) {
            text = "0%";
            direction = "";
        } else if (previousCount == 0) {
            text = "↑ new (none last " + unit + ")";
            direction = "up";
        } else {
            long percent = Math.round(Math.abs(currentCount - previousCount) * 100.0 / previousCount);
            if (currentCount > previousCount) {
                text = "↑ " + percent + "%";
                direction = "up";
            } else if (currentCount < previousCount) {
                text = "↓ " + percent + "%";
                direction = "down";
            } else {
                text = "0%";
                direction = "";
            }
        }

        Map<String, Object> trend = new HashMap<>();
        trend.put("label", label);
        trend.put("text", text);
        trend.put("direction", direction);
        return trend;
    }

    /**
     * Dashboard reporting periods. Each period is aligned to the calendar
     * (today, this week starting Monday, this month, this meteorological
     * season, this year) and compared against the period right before it.
     */
    private enum Period {
        DAILY("Daily", "day"),
        WEEKLY("Weekly", "week"),
        MONTHLY("Monthly", "month"),
        SEASONAL("Seasonal", "season"),
        YEARLY("Yearly", "year");

        private final String label;
        private final String unit;

        Period(String label, String unit) {
            this.label = label;
            this.unit = unit;
        }

        /** Start of the period containing the given time. */
        LocalDateTime start(LocalDateTime now) {
            LocalDate today = now.toLocalDate();
            return switch (this) {
                case DAILY -> today.atStartOfDay();
                case WEEKLY -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay();
                case MONTHLY -> today.withDayOfMonth(1).atStartOfDay();
                // Seasons start in Dec (winter), Mar (spring), Jun (summer), Sep (fall)
                case SEASONAL -> today.withDayOfMonth(1)
                        .minusMonths(today.getMonthValue() % 3)
                        .atStartOfDay();
                case YEARLY -> today.withDayOfYear(1).atStartOfDay();
            };
        }

        /** Move a period start by the given number of periods (-1 = previous, 1 = next). */
        LocalDateTime shift(LocalDateTime start, int amount) {
            return switch (this) {
                case DAILY -> start.plusDays(amount);
                case WEEKLY -> start.plusWeeks(amount);
                case MONTHLY -> start.plusMonths(amount);
                case SEASONAL -> start.plusMonths(3L * amount);
                case YEARLY -> start.plusYears(amount);
            };
        }
    }

    /** Count incidents created in [from, to). */
    private static long countBetween(List<Incident> incidents, LocalDateTime from, LocalDateTime to) {
        return incidents.stream()
                .filter(i -> !i.createdTime().isBefore(from) && i.createdTime().isBefore(to))
                .count();
    }

    @GetMapping({"/heatmap"})
    public String heatmap(@CookieValue(value = "SESSION", required = false) String session, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        model.addAttribute("mapStyleUrl", mapStyleUrl);
        model.addAttribute("mapCenterLat", mapCenterLat);
        model.addAttribute("mapCenterLon", mapCenterLon);
        model.addAttribute("mapZoom", mapZoom);

        IncidentData data = loadIncidentData();
        AuthenticationController.Session user = AuthenticationController.getSession(db, session);
        boolean isAdmin = user != null && user.isAdmin();
        String userId = user != null ? user.userId() : null;

        // Plain values only, so they serialize cleanly into the page script
        model.addAttribute("incidents", data.incidents().stream()
                .map(incident -> {Map<String, Object> fields = new HashMap<>();
                        fields.put("latitude", incident.latitude());
                        fields.put("longitude", incident.longitude());
                        // Machine-readable timestamp so heatmap.js can filter incidents by the calendar's date range
                        fields.put("createdIso", incident.createdTime().toString());
                        if (isAdmin) {
                            fields.put("incidentId", incident.incidentId());
                            fields.put("location", incident.location());
                            fields.put("injurySeverity", incident.injurySeverity());
                            fields.put("driverPresent", incident.driverPresent());
                            fields.put("vehicleMake", incident.vehicleMake());
                            fields.put("vehicleModel", incident.vehicleModel());
                            fields.put("vehicleColor", incident.vehicleColor());
                            fields.put("vehicleYear", incident.vehicleYear());
                            fields.put("createdTime", incident.createdTime().format(DISPLAY_TIME));
                            fields.put("hideInfo", incident.hideInfo());
                            // Admins can open every incident; everyone else only their own reports.
                            fields.put("canViewDetails", isAdmin
                                    || (userId != null && userId.equals(data.owners().get(incident.incidentId()))));
                            
                            if (!incident.hideInfo()) {
                                    fields.put("imageId", incident.imageId());
                                    fields.put("licensePlate", incident.licensePlate());
                                    fields.put("driverInformation", incident.driverInformation());
                                    fields.put("extraComment", incident.extraComment());
                            }
                        }
                        return fields;
                }).toList());
        return "heatmapView";
    }

    /**
     * Send the most recent incident to its detail page. With no incidents the
     * page shows an empty state instead.
     */
    @GetMapping({"/incident"})
    public String incidents(@CookieValue(value = "SESSION", required = false) String session, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }

        List<Incident> incidents = reportedBy(db, session, loadIncidentData());
        if (incidents.isEmpty()) {
            model.addAttribute("incidents", incidents);
            return "incidentView";
        }
        return "redirect:/incident/" + incidents.get(0).incidentId(); }

    /**
     * The picker's no-script fallback posts the chosen id here, which is
     * redirected to the incident's own path so only /incident/{id} is used.
     */
    @PostMapping({"/incident"})
    public String pickIncident(@CookieValue(value = "SESSION", required = false) String session,
                @RequestParam String id) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        IncidentData data = loadIncidentData();
        return reportedBy(db, session, data).stream()
                .filter(incident -> incident.incidentId().equals(id))
                .findFirst()
                .map(incident -> "redirect:/incident/" + incident.incidentId())
                .orElse("redirect:/incident"); }

    @GetMapping({"/incident/{id}"})
    public String incident(@CookieValue(value = "SESSION", required = false) String session,
                @PathVariable String id, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }

        IncidentData data = loadIncidentData();
        List<Incident> incidents = reportedBy(db, session, data);
        Incident incident = incidents.stream()
                .filter(i -> i.incidentId().equals(id))
                .findFirst()
                .orElse(null);
        if (incident == null) {
            // Not this account's incident (or a sample): send them back to their list.
            return "redirect:/incident";
        }

        // Private fields are masked for everyone but admins
        boolean canSeePrivate = AuthenticationController.isAdminSession(db, session);

        model.addAttribute("incidents", visibleTo(db, session, incidents));

        // Neighbours in the account's newest-first list drive the picker's step buttons
        int position = incidents.indexOf(incident);
        model.addAttribute("incidentPosition", position + 1);
        model.addAttribute("newerIncidentId", position > 0 ? incidents.get(position - 1).incidentId() : null);
        model.addAttribute("olderIncidentId", position >= 0 && position < incidents.size() - 1
                ? incidents.get(position + 1).incidentId() : null);

        model.addAttribute("incident", canSeePrivate ? incident : Incident.hideInfo(incident));
        model.addAttribute("canSeePrivate", canSeePrivate);
        model.addAttribute("databaseIncidentIds", data.databaseIds());
        return "incidentView";
    }

    /**
     * Save the additional comments of a database incident. Only admins may
     * edit them. Sample incidents have no row to save to, so they report a
     * failed save.
     */
    @PostMapping({"/incident/{id}/comments"})
    public String saveAdditionalComments(@CookieValue(value = "SESSION", required = false) String session,
                @PathVariable String id, @RequestParam String additionalComments) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (!AuthenticationController.isAdminSession(db, session)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only admins can edit incident notes");
        }

        // Browsers send line breaks as \r\n, but maxlength counts them as one character
        String comments = additionalComments.replace("\r\n", "\n").strip();
        if (comments.length() > MAX_ADDITIONAL_COMMENTS_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Additional comments are too long");
        }

        IncidentData data = loadIncidentData();
        String incidentId = findIncident(data, id).incidentId();
        boolean saved = db != null && data.databaseIds().contains(incidentId)
                && db.updateAdditionalComments(Long.parseLong(incidentId), comments.isEmpty() ? null : comments);
        return "redirect:/incident/" + incidentId + "?commentsSaved=" + saved; }

    @PostMapping({"/incident/{id}/delete"})
    public String deleteIncident(@CookieValue(value = "SESSION", required = false) String session,
                @PathVariable String id) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }

        IncidentData data = loadIncidentData();
        // Admins may delete anything; users may delete only their own reports.
        Incident target = reportedBy(db, session, data).stream()
                .filter(incident -> incident.incidentId().equals(id))
                .findFirst()
                .orElse(null);
        if (target != null && db != null && data.databaseIds().contains(target.incidentId())) {
            String ownerId = data.owners().get(target.incidentId());
            db.deleteIncident(Long.parseLong(target.incidentId()), AuthenticationController.getUserID(db, session));
            if (ownerId != null) {
                db.createNotification(ownerId, "An incident you reported (ID " + target.incidentId() + ") was deleted.", "incident_deleted");
            }
        }
        return "redirect:/incident"; }

    /**
     * Serve the photo stored in the database for a database incident. The
     * database incidents use imageId "incident-{incidentId}", so this mapping
     * lines up with the existing image tags. Missing photos return 404 and the
     * pages fall back to the placeholder image.
     */
    @GetMapping({"/Images/incident-{id}"})
    public ResponseEntity<byte[]> incidentPhoto(@CookieValue(value = "SESSION", required = false) String session,
                @PathVariable long id) {
        if (!AuthenticationController.isValidSession(db, session) || db == null) {
            return ResponseEntity.notFound().build();
        }

        // Only admins and the reporting account may fetch an incident's photo
        Incident incident = findVisibleIncident(db, session, loadIncidentData(), String.valueOf(id));

        // Photos of private incidents are only served to admins
        if (!AuthenticationController.isAdminSession(db, session)
                && incident.hideInfo()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        List<Map<String, Object>> photos = db.getIncidentPhotos(id);
        if (photos.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        byte[] photoData = (byte[]) photos.get(0).get("photo_data");
        if (photoData == null) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(imageMediaType(text(photos.get(0).get("format"))))
                .body(photoData);
    }

    private static MediaType imageMediaType(String format) {
        if (!format.isEmpty()) {
            try {
                return MediaType.parseMediaType("image/" + format.toLowerCase());
            } catch (IllegalArgumentException ignored) {
                // fall through to the generic type
            }
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }


    @PostMapping({"/reports"})
    public String searchReports(@CookieValue(value = "SESSION", required = false) String session,
                    @RequestParam(defaultValue = "") String keyword,
                    @RequestParam(defaultValue = "10") int limit,
                    @RequestParam (defaultValue = "") String vehicleMake,
                    @RequestParam (defaultValue = "") String vehicleModel,
                    @RequestParam (defaultValue = "") String vehicleColor,
                    @RequestParam (defaultValue = "-1") int startYear,
                    @RequestParam (defaultValue = "-1") int endYear,
                    @RequestParam (defaultValue = "") String licensePlate,
                    @RequestParam (defaultValue = "") String location,
                    HttpSession httpSession) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (!AuthenticationController.isAdminSession(db, session)) {
            return "redirect:/incident";
        }

        httpSession.setAttribute("keyword", keyword.trim());
        httpSession.setAttribute("vehicleMake", vehicleMake.trim());
        httpSession.setAttribute("vehicleModel", vehicleModel.trim());
        httpSession.setAttribute("vehicleColor", vehicleColor.trim());
        httpSession.setAttribute("startYear", startYear);
        httpSession.setAttribute("endYear", endYear);
        httpSession.setAttribute("licensePlate", licensePlate.trim());
        httpSession.setAttribute("location", location.trim());

        return "redirect:/reports?limit=" + limit; 
    }

    /**
     * The calendar's range arrives as start/stop (inclusive ISO dates) or
     * allTime=true. It is kept in the session like the other filters so the
     * page buttons keep it; with no range chosen yet the 1st of the current
     * month through today is used, matching the calendar's default.
     * The time-of-day window arrives as startTime/stopTime ("HH:mm") or
     * anyTime=true, and is kept in the session the same way.
     */
    @GetMapping({"/reports"})
    public String reports(@CookieValue(value = "SESSION", required = false) String session,
                        @RequestParam(defaultValue = "1") int pageNum,
                        @RequestParam(defaultValue = "10") int limit,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate stop,
                        @RequestParam(defaultValue = "false") boolean allTime,
                        @RequestParam(required = false) @DateTimeFormat(pattern = "HH:mm") LocalTime startTime,
                        @RequestParam(required = false) @DateTimeFormat(pattern = "HH:mm") LocalTime stopTime,
                        @RequestParam(defaultValue = "false") boolean anyTime,
                        HttpSession httpSession, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (!AuthenticationController.isAdminSession(db, session)) {
            return "redirect:/incident";
        }
        if (limit <= 0) limit = 10;


        String keyword = (String) httpSession.getAttribute("keyword");
        String vehicleMake = (String) httpSession.getAttribute("vehicleMake");
        String vehicleModel = (String) httpSession.getAttribute("vehicleModel");
        String vehicleColor = (String) httpSession.getAttribute("vehicleColor");
        Integer startYearAtt = (Integer) httpSession.getAttribute("startYear");
        int startYear = startYearAtt == null ? -1 : startYearAtt;
        Integer endYearAtt = (Integer) httpSession.getAttribute("endYear");
        int endYear = endYearAtt == null ? -1 : endYearAtt;
        String licensePlate = (String) httpSession.getAttribute("licensePlate");
        String location = (String) httpSession.getAttribute("location");

        if (allTime) {
            httpSession.setAttribute("rangeAllTime", true);
            httpSession.removeAttribute("rangeStart");
            httpSession.removeAttribute("rangeStop");
        } else if (start != null && stop != null) {
            httpSession.setAttribute("rangeAllTime", false);
            httpSession.setAttribute("rangeStart", start.isAfter(stop) ? stop : start);
            httpSession.setAttribute("rangeStop", start.isAfter(stop) ? start : stop);
        }
        boolean rangeAllTime = Boolean.TRUE.equals(httpSession.getAttribute("rangeAllTime"));
        LocalDate rangeStart = (LocalDate) httpSession.getAttribute("rangeStart");
        LocalDate rangeStop = (LocalDate) httpSession.getAttribute("rangeStop");
        if (!rangeAllTime && (rangeStart == null || rangeStop == null)) {
            // Current month so far, matching the calendar's default
            rangeStop = LocalDate.now(timeZone);
            rangeStart = rangeStop.withDayOfMonth(1);
        }
        // stop is inclusive, so include everything up to the start of the following day
        LocalDateTime rangeFrom = rangeAllTime ? null : rangeStart.atStartOfDay();
        LocalDateTime rangeUntil = rangeAllTime ? null : rangeStop.plusDays(1).atStartOfDay();

        if (anyTime) {
            httpSession.removeAttribute("rangeStartTime");
            httpSession.removeAttribute("rangeStopTime");
        } else if (startTime != null && stopTime != null) {
            httpSession.setAttribute("rangeStartTime", startTime);
            httpSession.setAttribute("rangeStopTime", stopTime);
        }
        LocalTime timeFrom = (LocalTime) httpSession.getAttribute("rangeStartTime");
        LocalTime timeUntil = (LocalTime) httpSession.getAttribute("rangeStopTime");

        List<Incident> filteredIncidents = loadIncidentData().incidents().stream()
                .filter(incident -> rangeFrom == null
                        || (!incident.createdTime().isBefore(rangeFrom) && incident.createdTime().isBefore(rangeUntil)))
                .filter(incident -> timeFilter(incident, timeFrom, timeUntil))
                .filter(incident -> keywordFilter(incident, keyword))
                .filter(incident -> vehicleFilter(incident, vehicleMake, vehicleModel, vehicleColor))
                .filter(incident -> yearFilter(incident, startYear, endYear))
                .filter(incident -> licensePlate == null ? true : 
                            incident.licensePlate().toLowerCase().contains(licensePlate.toLowerCase()))
                .filter(incident -> location == null ? true : incident.location().toLowerCase().contains(location.toLowerCase()))
                .sorted(Comparator.comparing(Incident::createdTime).reversed())
                .toList();

        int totalPages = Math.max(1, (int) Math.ceil(filteredIncidents.size() / (double) limit));
        int from = (Math.min(pageNum, totalPages) - 1) * limit;
        int to = Math.min(from + limit, filteredIncidents.size());
        
        model.addAttribute("incidents", filteredIncidents.subList(from, to));
        model.addAttribute("limit", limit);
        model.addAttribute("totalPages", totalPages);
        model.addAttribute("currentPage", Math.min(pageNum, totalPages));
        model.addAttribute("pageButtons", pageButtons(Math.min(pageNum, totalPages), totalPages));
        model.addAttribute("vehicleMakes", db != null ? db.getAllVehicleMakes() : List.of());
        model.addAttribute("vehicleModels", db != null ? db.getAllVehicleModels(vehicleMake) : List.of());
        model.addAttribute("keyword", keyword);
        model.addAttribute("vehicleMake", vehicleMake);
        model.addAttribute("vehicleModel", vehicleModel);
        model.addAttribute("vehicleColor", vehicleColor);
        model.addAttribute("startYear", startYear);
        model.addAttribute("endYear", endYear);
        model.addAttribute("licensePlate", licensePlate);
        model.addAttribute("location", location);
        // Lets the calendar show the range this page was filtered by
        model.addAttribute("rangeAllTime", rangeAllTime);
        model.addAttribute("rangeStart", rangeAllTime ? null : rangeStart.toString());
        model.addAttribute("rangeStop", rangeAllTime ? null : rangeStop.toString());
        // "HH:mm", the format the calendar's time inputs use
        if (timeFrom != null && timeUntil != null) {
            model.addAttribute("rangeStartTime", timeFrom.format(TIME_INPUT));
            model.addAttribute("rangeStopTime", timeUntil.format(TIME_INPUT));
        }

        return "reportsView";
    }

    /** Compatibility overload for callers that do not use the time-of-day filter. */
    public String reports(String session, int pageNum, int limit, LocalDate start, LocalDate stop,
                          boolean allTime, HttpSession httpSession, Model model) {
        return reports(session, pageNum, limit, start, stop, allTime, null, null, false, httpSession, model);
    }

    @PostMapping("/reports/export") @ResponseBody 
    public List<Map<String, Object>> expoertIncidents(
                        @CookieValue(value = "SESSION", required = false) String session, 
                        @RequestParam(defaultValue = "all") String selection,
                        @RequestBody(required = false) List<String> incidentIds,
                        HttpSession httpSession) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return List.of();
        }
        // Export returns unmasked incidents, so it is admin-only like the reports page itself
        if (!AuthenticationController.isAdminSession(db, session)) {
            return List.of();
        }
        // The body is optional; with no ids sent, a "selected" export matches nothing
        final List<String> selectedIds;
        if (incidentIds == null) {
            selectedIds = List.of();
        } else {
            selectedIds = incidentIds;
        }

        List<Incident> filteredIncidents = new ArrayList<>();

        if (selection.equals("all")) {
            return loadIncidentData().incidents().stream()
                .sorted(Comparator.comparing(Incident::createdTime).reversed())
                .map(i -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("Incident ID", i.incidentId());
                    row.put("Date", i.createdTime().format(DISPLAY_TIME));
                    row.put("Location", i.location());
                    row.put("Vehicle", i.vehicleColor() + " " + i.vehicleYear() + 
                        " " + i.vehicleMake() + " " + i.vehicleModel());
                    row.put("License Plate", i.licensePlate());
                    row.put("Driver Present", i.driverPresent() ? "Yes" : "No");
                    return row;
                }).toList();
        } else {
            String keyword = (String) httpSession.getAttribute("keyword");
            String vehicleMake = (String) httpSession.getAttribute("vehicleMake");
            String vehicleModel = (String) httpSession.getAttribute("vehicleModel");
            String vehicleColor = (String) httpSession.getAttribute("vehicleColor");
            Integer startYearAtt = (Integer) httpSession.getAttribute("startYear");
            int startYear = startYearAtt == null ? -1 : startYearAtt;
            Integer endYearAtt = (Integer) httpSession.getAttribute("endYear");
            int endYear = endYearAtt == null ? -1 : endYearAtt;
            String licensePlate = (String) httpSession.getAttribute("licensePlate");
            String location = (String) httpSession.getAttribute("location");

            boolean rangeAllTime = Boolean.TRUE.equals(httpSession.getAttribute("rangeAllTime"));
            LocalDate rangeStart = (LocalDate) httpSession.getAttribute("rangeStart");
            LocalDate rangeStop = (LocalDate) httpSession.getAttribute("rangeStop");
            if (!rangeAllTime && (rangeStart == null || rangeStop == null)) {
                // Current month so far, matching the calendar's default
                rangeStop = LocalDate.now(timeZone);
                rangeStart = rangeStop.withDayOfMonth(1);
            }
            // stop is inclusive, so include everything up to the start of the following day
            LocalDateTime rangeFrom = rangeAllTime ? null : rangeStart.atStartOfDay();
            LocalDateTime rangeUntil = rangeAllTime ? null : rangeStop.plusDays(1).atStartOfDay();
            LocalTime timeFrom = (LocalTime) httpSession.getAttribute("rangeStartTime");
            LocalTime timeUntil = (LocalTime) httpSession.getAttribute("rangeStopTime");

            return loadIncidentData().incidents().stream()
                    .filter(i -> selection.equals("filtered") || selectedIds.contains(i.incidentId()))
                    .filter(incident -> rangeFrom == null
                            || (!incident.createdTime().isBefore(rangeFrom) && incident.createdTime().isBefore(rangeUntil)))
                    .filter(incident -> timeFilter(incident, timeFrom, timeUntil))
                    .filter(incident -> keywordFilter(incident, keyword))
                    .filter(incident -> vehicleFilter(incident, vehicleMake, vehicleModel, vehicleColor))
                    .filter(incident -> yearFilter(incident, startYear, endYear))
                    .filter(incident -> licensePlate == null ? true : 
                                incident.licensePlate().toLowerCase().contains(licensePlate.toLowerCase()))
                    .filter(incident -> location == null ? true : incident.location().toLowerCase().contains(location.toLowerCase()))
                    .sorted(Comparator.comparing(Incident::createdTime).reversed())
                    .map(i -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("Incident ID", i.incidentId());
                    row.put("Date", i.createdTime().format(DISPLAY_TIME));
                    row.put("Location", i.location());
                    row.put("Vehicle", i.vehicleColor() + " " + i.vehicleYear() + 
                        " " + i.vehicleMake() + " " + i.vehicleModel());
                    row.put("License Plate", i.licensePlate());
                    row.put("Driver Present", i.driverPresent() ? "Yes" : "No");
                    return row;
                }).toList();
        }
    }

    @GetMapping({"/api/models"}) @ResponseBody
    public List<String> vehicleModels(@CookieValue(value = "SESSION", required = false) String session, 
                        @RequestParam(defaultValue = "") String vehicleMake) {
        if (!AuthenticationController.isAdminSession(db, session) || db == null) {
            return List.of();
        }

        return db.getAllVehicleModels(vehicleMake);
    }

    @GetMapping({"/api/locations"}) @ResponseBody
    public List<String> citySearch(@RequestParam String q) {
        return LocationModel.filterCities(q);
    }

    private static boolean keywordFilter(Incident incident, String keyword) {
        if (keyword == null || keyword.isEmpty()) {
            return true;
        }
        String lowerKeyword = keyword.toLowerCase();
        return incident.incidentId().toLowerCase().contains(lowerKeyword) ||
                incident.driverInformation().toLowerCase().contains(lowerKeyword) ||
                incident.extraComment().toLowerCase().contains(lowerKeyword) ||
                incident.additionalComments().toLowerCase().contains(lowerKeyword);
    }

    private static boolean vehicleFilter(Incident incident, String vehicleMake, String vehicleModel, String vehicleColor) {
        if ((vehicleMake == null || vehicleMake.isEmpty()) && 
            (vehicleModel == null || vehicleModel.isEmpty()) &&
            (vehicleColor == null || vehicleColor.isEmpty())) {
            return true;
        }
        boolean makeMatches = vehicleMake == null || vehicleMake.isEmpty() || 
            incident.vehicleMake().toLowerCase().contains(vehicleMake.toLowerCase());
        boolean modelMatches = vehicleModel == null || vehicleModel.isEmpty() || 
            incident.vehicleModel().toLowerCase().contains(vehicleModel.toLowerCase());
        boolean colorMatches = vehicleColor == null || vehicleColor.isEmpty() || 
            incident.vehicleColor().toLowerCase().contains(vehicleColor.toLowerCase());
        return makeMatches && modelMatches && colorMatches;
    }

    /**
     * Time-of-day window on every day; null means any time. The stop minute is
     * inclusive, and a start after the stop wraps past midnight (22:00 - 02:00).
     */
    private static boolean timeFilter(Incident incident, LocalTime from, LocalTime until) {
        if (from == null || until == null) {
            return true;
        }
        int minute = incident.createdTime().getHour() * 60 + incident.createdTime().getMinute();
        int fromMinute = from.getHour() * 60 + from.getMinute();
        int untilMinute = until.getHour() * 60 + until.getMinute();
        if (fromMinute <= untilMinute) {
            return minute >= fromMinute && minute <= untilMinute;
        }
        return minute >= fromMinute || minute <= untilMinute;
    }

    private static boolean yearFilter(Incident incident, int startYear, int endYear) {
        return (startYear == -1 || startYear <= incident.vehicleYear()) && (endYear == -1 || endYear >= incident.vehicleYear());        
    }

    /**
     * Helper to build a list of page buttons
     */
    private static List<Integer> pageButtons(int current, int total) {
    List<Integer> buttons = new ArrayList<>();
    if (total <= 7) {
        for (int i = 1; i <= total; i++) {
            buttons.add(i);
        }
    } else if (current <= 4) {
        for (int i = 1; i <= 5; i++) {
            buttons.add(i);
        }
        buttons.add(-1);
        buttons.add(total);
    } else if (current >= total - 3) {
        buttons.add(1);
        buttons.add(-1);
        for (int i = total - 4; i <= total; i++) {
            buttons.add(i);
        }
    } else {
        buttons.add(1);
        buttons.add(-1);
        for (int i = current - 1; i <= current + 1; i++) {
            buttons.add(i);
        }
        buttons.add(-1);
        buttons.add(total);
    }
    return buttons;
}

    @GetMapping({"/settings"})
    public String settings(@CookieValue(value = "SESSION", required = false) String session, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (model == null) {
            model = new ExtendedModelMap();
        }
        AuthenticationController.Session sess = AuthenticationController.getSession(db, session);
        String username = "";
        String fullName = "";
        if (sess != null) {
            username = sess.username();
            fullName = db.getFullName(sess.userId());
        }
        model.addAttribute("username", username);
        model.addAttribute("accountUsername", username);
        model.addAttribute("currentUsername", username);
        model.addAttribute("name", username);
        model.addAttribute("user", username);
        model.addAttribute("account", username);
        model.addAttribute("fullName", fullName);
        model.addAttribute("accountFullName", fullName);
        model.addAttribute("currentFullName", fullName);

        List<Map<String, Object>> notifications = new ArrayList<>();
        boolean hasUnreadNotifications = false;
        boolean notificationDotEnabled = true;
        if (sess != null && db != null) {
            notifications = db.getNotificationsByUser(sess.userId());
            hasUnreadNotifications = db.hasUnreadNotifications(sess.userId());
            notificationDotEnabled = db.isNotificationDotEnabled(sess.userId());
            db.markAllNotificationsViewed(sess.userId());
        }
        if (sess != null && sess.isAdmin()) {
            List<String> unreadBugs = new ArrayList<>(UNREAD_BUG_REPORTS);
            List<String> seenBugs = new ArrayList<>(SEEN_BUG_REPORTS);
            for (String bug : unreadBugs) {
                Map<String, Object> n = new HashMap<>();
                n.put("message", "Bug reported: " + bug);
                n.put("is_viewed", false);
                n.put("viewed", false);
                notifications.add(0, n);
                hasUnreadNotifications = true;
            }
            for (String bug : seenBugs) {
                Map<String, Object> n = new HashMap<>();
                n.put("message", "Bug reported: " + bug);
                n.put("is_viewed", true);
                n.put("viewed", true);
                notifications.add(n);
            }
            if (!unreadBugs.isEmpty()) {
                SEEN_BUG_REPORTS.addAll(UNREAD_BUG_REPORTS);
                UNREAD_BUG_REPORTS.clear();
            }
        }
        model.addAttribute("notifications", notifications);
        model.addAttribute("hasUnreadNotifications", hasUnreadNotifications);
        model.addAttribute("notificationDotEnabled", notificationDotEnabled);
        model.addAttribute("showNotificationDot", false);
        return "settingsView";
    }

    public String settings(@CookieValue(value = "SESSION", required = false) String session) {
        return settings(session, new ExtendedModelMap());
    }

    @PostMapping({"/settings"})
    public String settingsPost(@CookieValue(value = "SESSION", required = false) String session,
                              @RequestParam(required = false) String newUsername,
                              @RequestParam(required = false) String username,
                              @RequestParam(required = false) String fullName,
                              Model model) {
        String result = updateUsername(session, newUsername != null ? newUsername : username, model);
        if (!"redirect:/settings".equals(result)) {
            return result;
        }
        if (fullName != null) {
            AuthenticationController.updateFullName(db, session, fullName);
        }
        return "redirect:/settings";
    }

    public String settingsPost(String session, String newUsername, String username, Model model) {
        return settingsPost(session, newUsername, username, null, model);
    }

    @PostMapping({"/settings/username"})
    public String updateUsernameForm(@CookieValue(value = "SESSION", required = false) String session,
                                    @RequestParam(required = false) String newUsername,
                                    @RequestParam(required = false) String username,
                                    Model model) {
        return updateUsername(session, newUsername != null ? newUsername : username, model);
    }

    @PostMapping({"/settings/update-username"})
    public String updateUsernameForm2(@CookieValue(value = "SESSION", required = false) String session,
                                     @RequestParam(required = false) String newUsername,
                                     @RequestParam(required = false) String username,
                                     Model model) {
        return updateUsername(session, newUsername != null ? newUsername : username, model);
    }

    public String updateUsername(String session, String newUsername) {
        return updateUsername(session, newUsername, null);
    }

    public String updateUsername(String session, String newUsername, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        AuthenticationController.updateUsername(db, session, newUsername);
        return "redirect:/settings";
    }

    public String updateAccountUsername(String session, String newUsername) {
        return updateUsername(session, newUsername, null);
    }

    public String changeUsername(String session, String newUsername) {
        return updateUsername(session, newUsername, null);
    }

    @PostMapping({"/settings/fullname", "/settings/full-name"})
    public String updateFullNameForm(@CookieValue(value = "SESSION", required = false) String session,
                                    @RequestParam(required = false) String fullName,
                                    @RequestParam(required = false) String newFullName,
                                    Model model) {
        return updateFullName(session, newFullName != null ? newFullName : fullName, model);
    }

    public String updateFullNameForm(String session, String fullName, Model model) {
        return updateFullName(session, fullName, model);
    }

    @PostMapping({"/settings/update-fullname"})
    public String updateFullNameForm2(@CookieValue(value = "SESSION", required = false) String session,
                                     @RequestParam(required = false) String fullName,
                                     @RequestParam(required = false) String newFullName,
                                     Model model) {
        return updateFullName(session, newFullName != null ? newFullName : fullName, model);
    }

    public String updateFullName(String session, String newFullName) {
        return updateFullName(session, newFullName, null);
    }

    public String updateFullName(String session, String newFullName, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        AuthenticationController.updateFullName(db, session, newFullName);
        return "redirect:/settings";
    }

    public String updateAccountFullName(String session, String newFullName) {
        return updateFullName(session, newFullName, null);
    }

    public String changeFullName(String session, String newFullName) {
        return updateFullName(session, newFullName, null);
    }

    public String setFullName(String session, String newFullName) {
        return updateFullName(session, newFullName, null);
    }

    public String saveFullName(String session, String newFullName) {
        return updateFullName(session, newFullName, null);
    }

    /** Change password. Requires the current password; the result is shown on the settings page. */
    @PostMapping({"/settings/password", "/settings/update-password"})
    public String updatePasswordForm(@CookieValue(value = "SESSION", required = false) String session,
                                     @RequestParam(required = false) String currentPassword,
                                     @RequestParam(required = false) String newPassword) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (AuthenticationController.updatePassword(db, session, currentPassword, newPassword)) {
            return "redirect:/settings?passwordChanged";
        }
        return "redirect:/settings?passwordError";
    }

    // Bug reports are kept in memory until the admin notification system exists.
    // Capped so a user cannot fill the server's memory by submitting reports in a loop.
    private static final int MAX_BUG_REPORTS = 500;
    private static final int MAX_BUG_REPORT_LENGTH = 2000;
    private static final List<String> BUG_REPORTS = java.util.Collections.synchronizedList(new ArrayList<>());
    // TODO: make these thread-safe (e.g. Collections.synchronizedList like BUG_REPORTS); request threads
    //  modify them concurrently. Deferred while bug reports are in testing.
    private static final List<String> UNREAD_BUG_REPORTS = new ArrayList<>();
    private static final List<String> SEEN_BUG_REPORTS = new ArrayList<>();

    public static List<String> getBugReports() {
        synchronized (BUG_REPORTS) {
            return List.copyOf(BUG_REPORTS);
        }
    }

    public static List<String> getUnreadBugReports() {
        return UNREAD_BUG_REPORTS;
    }

    public static List<String> getSeenBugReports() {
        return SEEN_BUG_REPORTS;
    }

    @PostMapping({"/settings/bug-report", "/settings/report-bug", "/settings/bug"})
    public String reportBugForm(@CookieValue(value = "SESSION", required = false) String session,
                               @RequestParam(required = false) String bugReport,
                               @RequestParam(required = false) String message,
                               @RequestParam(required = false) String description,
                               Model model) {
        String text = bugReport != null ? bugReport
                : (message != null ? message : description);
        return reportBug(session, text, model);
    }

    public String reportBugForm(String session, String bugReport, Model model) {
        return reportBug(session, bugReport, model);
    }

    public String reportBug(String session, String bugReport) {
        return reportBug(session, bugReport, null);
    }

    public String reportBug(String session, String bugReport, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (AuthenticationController.isAdminSession(db, session)) {
            return "redirect:/settings";
        }
        String text = bugReport == null ? "" : bugReport.trim();
        if (text.length() > MAX_BUG_REPORT_LENGTH) {
            text = text.substring(0, MAX_BUG_REPORT_LENGTH);
        }
        if (!text.isEmpty() && BUG_REPORTS.size() < MAX_BUG_REPORTS) {
            BUG_REPORTS.add(text);
            if (db != null) {
                List<String> adminIds = db.getAdminUserIds();
                if (!adminIds.isEmpty()) {
                    for (String adminId : adminIds) {
                        db.createNotification(adminId, "Bug reported: " + text, "bug");
                    }
                } else {
                    UNREAD_BUG_REPORTS.add(text);
                }
            } else {
                UNREAD_BUG_REPORTS.add(text);
            }
        }
        return "redirect:/settings";
    }

    public String submitBugReport(String session, String bugReport) {
        return reportBug(session, bugReport, null);
    }

    public String submitBugReport(String session, String bugReport, Model model) {
        return reportBug(session, bugReport, model);
    }

    public String sendBugReport(String session, String bugReport) {
        return reportBug(session, bugReport, null);
    }

    public String createBugReport(String session, String bugReport) {
        return reportBug(session, bugReport, null);
    }

    public String reportIssue(String session, String bugReport) {
        return reportBug(session, bugReport, null);
    }

    @PostMapping({"/settings/notification-dot", "/settings/notifications/dot"})
    public String updateNotificationDotForm(@CookieValue(value = "SESSION", required = false) String session,
                                           @RequestParam(required = false) Boolean enabled,
                                           @RequestParam(required = false) String notificationDotEnabled,
                                           Model model) {
        boolean value = enabled != null;
        if (notificationDotEnabled != null) {
            value = "true".equalsIgnoreCase(notificationDotEnabled)
                    || "on".equalsIgnoreCase(notificationDotEnabled)
                    || "1".equals(notificationDotEnabled);
        }
        if (enabled != null) {
            value = enabled;
        }
        return updateNotificationDotEnabled(session, value, model);
    }

    public String updateNotificationDotEnabled(String session, boolean enabled) {
        return updateNotificationDotEnabled(session, enabled, null);
    }

    public String updateNotificationDotEnabled(String session, boolean enabled, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        if (db != null) {
            AuthenticationController.Session sess = AuthenticationController.getSession(db, session);
            if (sess != null) {
                db.updateNotificationDotEnabled(sess.userId(), enabled);
            }
        }
        return "redirect:/settings";
    }

    public String toggleNotificationDot(String session, boolean enabled) {
        return updateNotificationDotEnabled(session, enabled, null);
    }

    @PostMapping({"/settings/notifications/delete", "/settings/notifications/{id}/delete",
            "/settings/notification/delete", "/settings/notification/{id}/delete"})
    public String deleteNotificationForm(@CookieValue(value = "SESSION", required = false) String session,
                                        @PathVariable(required = false) Long id,
                                        @RequestParam(required = false) Long notificationId,
                                        @RequestParam(required = false) String message,
                                        Model model) {
        Long targetId = id != null ? id : notificationId;
        return deleteNotification(session, targetId, message, model);
    }

    public String deleteNotification(String session, Long notificationId) {
        return deleteNotification(session, notificationId, null, null);
    }

    public String deleteNotification(String session, Long notificationId, String message) {
        return deleteNotification(session, notificationId, message, null);
    }

    public String deleteNotification(String session, Long notificationId, String message, Model model) {
        if (!AuthenticationController.isValidSession(db, session)) {
            return "redirect:/login";
        }
        String bugText = message != null && message.startsWith("Bug reported: ")
                ? message.substring("Bug reported: ".length()) : message;
        UNREAD_BUG_REPORTS.remove(bugText);
        SEEN_BUG_REPORTS.remove(bugText);

        if (db != null) {
            AuthenticationController.Session sess = AuthenticationController.getSession(db, session);
            if (sess != null && notificationId != null && notificationId > 0) {
                db.deleteNotification(sess.userId(), notificationId);
            }
        }
        return "redirect:/settings";
    }

    public String removeNotification(String session, Long notificationId) {
        return deleteNotification(session, notificationId, null, null);
    }

    public String removeNotification(String session, Long notificationId, String message) {
        return deleteNotification(session, notificationId, message, null);
    }
}

