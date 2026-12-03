package Server.Model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import IBDCServer.Server.IBDCServerV021.Incident;
import IBDCServer.Server.IBDCServerV021.IncidentPhoto;
import IBDCServer.Server.IBDCServerV021.Location;
import IBDCServer.Server.IBDCServerV021.OffenderVehicle;

/**
 * DatabaseCommunicationContext provides JDBC operations for storing and retrieving
 * incident data, images, and user information.
 *
 * Incident information and incident images live in two separate tables
 * ({@code incidents} and {@code incident_photos}) that are linked by
 * {@code incident_id}. A {@code device_event_id} is only unique per user, so
 * the server-assigned {@code incident_id} is the reliable link.
 */
public class DatabaseCommunicationContext {

    /** Host name or address of the MySQL server. */
    private final String dbHost;
    /** Port of the MySQL server. */
    private final int dbPort;
    /** Name of the database schema. */
    private final String dbName;
    /** User name used to connect to MySQL. */
    private final String dbUser;
    /** Password used to connect to MySQL. */
    private final String dbPassword;

    /**
     * Create a database context for the given MySQL connection settings.
     *
     * @param host database server host
     * @param port database server port
     * @param name schema name
     * @param user login user
     * @param password login password
     */
    public DatabaseCommunicationContext(String host, int port, String name, String user, String password) {
        this.dbHost = host;
        this.dbPort = port;
        this.dbName = name;
        this.dbUser = user;
        this.dbPassword = password;
    }

    /**
     * Open a new database connection. Callers are responsible for closing it.
     *
     * @return an open JDBC connection
     * @throws SQLException if the database cannot be reached
     */
    public Connection getConnection() throws SQLException {
        return DriverManager.getConnection(getJdbcUrl(), dbUser, dbPassword);
    }

    /** Build the JDBC URL used by {@link #getConnection()}. */
    private String getJdbcUrl() {
        return "jdbc:mysql://" + dbHost + ":" + dbPort + "/" + dbName
                + "?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true";
    }

    /**
     * Store an incident, its linked photos, and the optional offender vehicle in a
     * single transaction. The photos and vehicle are linked to the incident via
     * its server-assigned incident_id.
     *
     * @param userId account that reported the incident
     * @param incident incident details from the mobile app
     * @param photos incident photos to store, or null
     * @param vehicle offender vehicle details, or null
     * @return the server-assigned incident_id on success, 0 on failure.
     */
    public long storeIncident(String userId, Incident incident, List<IncidentPhoto> photos,
                              OffenderVehicle vehicle) {
        String incidentSql = "INSERT INTO incidents (device_event_id, user_id, timestamp_ms, "
                + "latitude, longitude, location, accuracy_meters, distance_cm, time_offset_ms, is_anonymized) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String photoSql = "INSERT INTO incident_photos (incident_id, image_index, format, "
                + "image_data, contains_sensitive_data) VALUES (?, ?, ?, ?, ?)";
        String vehicleSql = "INSERT INTO offender_vehicles (incident_id, license_plate, "
                + "state_or_region, vehicle_make, vehicle_model, vehicle_color) "
                + "VALUES (?, ?, ?, ?, ?, ?)";

        Connection conn = null;
        try {
            conn = getConnection();
            conn.setAutoCommit(false);

            int deviceEventId = incident.getDeviceEventId();
            Location location = incident.getLocation();

            String cityState = LocationModel.getCityState(location.getLatitude(), location.getLongitude());

            long incidentId;
            try (PreparedStatement ps = conn.prepareStatement(incidentSql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setInt(1, deviceEventId);
                ps.setString(2, userId);
                ps.setLong(3, incident.getTimestampMs());
                ps.setDouble(4, location.getLatitude());
                ps.setDouble(5, location.getLongitude());
                ps.setString(6, cityState);
                ps.setFloat(7, location.getAccuracyMeters());
                ps.setInt(8, incident.getDistanceCm());
                ps.setFloat(9, incident.getTimeOffsetMs());
                ps.setBoolean(10, incident.getIsAnonymized());
                ps.executeUpdate();

                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (!keys.next()) {
                        throw new SQLException("No incident_id returned for device_event_id " + deviceEventId);
                    }
                    incidentId = keys.getLong(1);
                }
            }

            if (photos != null && !photos.isEmpty()) {
                try (PreparedStatement ps = conn.prepareStatement(photoSql)) {
                    for (IncidentPhoto photo : photos) {
                        ps.setLong(1, incidentId);
                        ps.setInt(2, photo.getImageIndex());
                        ps.setString(3, photo.getFormat());
                        ps.setBytes(4, photo.getImageData().toByteArray());
                        ps.setBoolean(5, photo.getContainsSensitiveData());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }

            if (vehicle != null && hasVehicleData(vehicle)) {
                try (PreparedStatement ps = conn.prepareStatement(vehicleSql)) {
                    ps.setLong(1, incidentId);
                    ps.setString(2, vehicle.getLicensePlate());
                    ps.setString(3, vehicle.getStateOrRegion());
                    ps.setString(4, vehicle.getVehicleMake());
                    ps.setString(5, vehicle.getVehicleModel());
                    ps.setString(6, vehicle.getVehicleColor());
                    ps.executeUpdate();
                }
            }

            if (vehicle != null) {
                // Protobuf string getters never return null; an unset field is ""
                if (!vehicle.getVehicleMake().isEmpty()) {
                    storeVehicleMake(vehicle.getVehicleMake());
                    if (!vehicle.getVehicleModel().isEmpty()) {
                        storeVehicleModel(vehicle.getVehicleMake(), vehicle.getVehicleModel());
                    }
                }
            }

            conn.commit();
            return incidentId;
        } catch (SQLException e) {
            System.err.println("Error storing incident: " + e.getMessage());
            rollbackQuietly(conn);
            return 0;
        } finally {
            closeQuietly(conn);
        }
    }

    /**
     * Store a single incident photo linked to an incident by incident_id.
     *
     * @param incidentId incident the photo belongs to
     * @param imageIndex zero-based index of the photo within the event
     * @param format image format, such as JPEG or PNG
     * @param imageData binary image payload
     * @param containsSensitiveData whether the photo is flagged for anonymization
     * @return true when the photo was inserted
     */
    public boolean storeIncidentPhoto(long incidentId, int imageIndex, String format,
                                      byte[] imageData, boolean containsSensitiveData) {
        String sql = "INSERT INTO incident_photos (incident_id, image_index, format, "
                + "image_data, contains_sensitive_data) VALUES (?, ?, ?, ?, ?)";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setLong(1, incidentId);
            ps.setInt(2, imageIndex);
            ps.setString(3, format);
            ps.setBytes(4, imageData);
            ps.setBoolean(5, containsSensitiveData);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error storing incident photo: " + e.getMessage());
            return false;
        }
    }

    /**
     * Store a vehicle make in the database if it doesn't already exist.
     *
     * @param makeName make to store
     * @return true when a new make was inserted
     */
    public boolean storeVehicleMake(String makeName) {
        String sql = "INSERT IGNORE INTO vehicle_makes (make_name) VALUES (?)";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, makeName);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error storing vehicle make: " + e.getMessage());
            return false;
        }
    }

    /**
     * Add a model under an existing make, ignoring it if the pair is already stored.
     *
     * @param makeName name of the parent make
     * @param modelName model to add
     * @return true when a new model row was inserted, false otherwise
     */
    public boolean storeVehicleModel(String makeName, String modelName) {
        String sql = "SELECT make_id FROM vehicle_makes WHERE make_name = ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, makeName);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                int makeId = rs.getInt("make_id");
                String modelSql = "INSERT IGNORE INTO vehicle_models (make_id, model_name) VALUES (?, ?)";
                PreparedStatement modelPs = conn.prepareStatement(modelSql);
                modelPs.setInt(1, makeId);
                modelPs.setString(2, modelName);
                return modelPs.executeUpdate() > 0;
            }
        } catch (SQLException e) {
            System.err.println("Error storing vehicle model: " + e.getMessage());
            return false;
        }
        return false;
    }

    /**
     * Persist a new login session for an active, non-suspended account.
     * Only the SHA-256 hash of the raw token is stored.
     *
     * @param sessionId raw session token issued to the client
     * @param userId account the session belongs to
     * @param expiresAt instant after which the session is no longer valid
     * @return true when the session row was inserted, false otherwise
     */
    public boolean storeSession(String sessionId, String userId, Instant expiresAt) {
        String sql = "INSERT INTO sessions (user_id, auth_token_hash, expires_at) " +
            "SELECT user_id, ?, ? FROM users WHERE user_id = ? AND is_suspended = 0";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, sha256Hex(sessionId));
            ps.setTimestamp(2, Timestamp.from(expiresAt));
            ps.setString(3, userId);
            return ps.executeUpdate() > 0;            
        } catch (SQLException e) {
            System.err.println("Error storing session: " + e.getMessage());
            return false;
        }
    }


    /**
     * Get all incidents for a specific user, newest first.
     *
     * @param userId account whose incidents to load
     * @param limit maximum number of incidents to return
     * @param offset number of incidents to skip
     * @return incident rows, or an empty list when the query fails
     */
    public List<Map<String, Object>> getIncidentsByUser(String userId, int limit, int offset) {
        List<Map<String, Object>> incidents = new ArrayList<>();

        String sql = "SELECT incident_id, device_event_id, user_id, timestamp_ms, latitude, "
                + "longitude, accuracy_meters, distance_cm, time_offset_ms, is_anonymized "
                + "FROM incidents WHERE user_id = ? ORDER BY timestamp_ms DESC LIMIT ? OFFSET ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, userId);
            ps.setInt(2, limit);
            ps.setInt(3, offset);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> incident = new HashMap<>();
                    incident.put("incident_id", rs.getLong("incident_id"));
                    incident.put("device_event_id", rs.getInt("device_event_id"));
                    incident.put("user_id", rs.getString("user_id"));
                    incident.put("timestamp_ms", rs.getLong("timestamp_ms"));
                    incident.put("latitude", rs.getDouble("latitude"));
                    incident.put("longitude", rs.getDouble("longitude"));
                    incident.put("accuracy_meters", rs.getFloat("accuracy_meters"));
                    incident.put("distance_cm", rs.getInt("distance_cm"));
                    incident.put("time_offset_ms", rs.getFloat("time_offset_ms"));
                    incident.put("is_anonymized", rs.getBoolean("is_anonymized"));
                    incidents.add(incident);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching incidents: " + e.getMessage());
        }

        return incidents;
    }

    /**
     * Get incidents across all users, newest first, joined with any reported
     * offender vehicle. Used by the web front end.
     *
     * @param limit maximum number of incidents to return
     * @param offset number of incidents to skip
     * @return incident rows, or an empty list when the query fails
     */
    public List<Map<String, Object>> getAllIncidents(int limit, int offset) {
        List<Map<String, Object>> incidents = new ArrayList<>();

        String sql = "SELECT i.incident_id, i.user_id, i.device_event_id, i.timestamp_ms, i.latitude, "
                + "i.longitude, i.accuracy_meters, i.distance_cm, i.time_offset_ms, i.is_anonymized, "
                + "i.additional_comments, v.license_plate, v.state_or_region, v.vehicle_make, v.vehicle_model, v.vehicle_color "
                + "FROM incidents i "
                + "LEFT JOIN offender_vehicles v ON v.incident_id = i.incident_id "
                + "ORDER BY i.timestamp_ms DESC LIMIT ? OFFSET ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setInt(1, limit);
            ps.setInt(2, offset);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> incident = new HashMap<>();
                    incident.put("incident_id", rs.getLong("incident_id"));
                    incident.put("user_id", rs.getString("user_id"));
                    incident.put("device_event_id", rs.getInt("device_event_id"));
                    incident.put("timestamp_ms", rs.getLong("timestamp_ms"));
                    incident.put("latitude", rs.getDouble("latitude"));
                    incident.put("longitude", rs.getDouble("longitude"));
                    incident.put("accuracy_meters", rs.getFloat("accuracy_meters"));
                    incident.put("distance_cm", rs.getInt("distance_cm"));
                    incident.put("time_offset_ms", rs.getFloat("time_offset_ms"));
                    incident.put("is_anonymized", rs.getBoolean("is_anonymized"));
                    incident.put("additional_comments", rs.getString("additional_comments"));
                    incident.put("license_plate", rs.getString("license_plate"));
                    incident.put("state_or_region", rs.getString("state_or_region"));
                    incident.put("vehicle_make", rs.getString("vehicle_make"));
                    incident.put("vehicle_model", rs.getString("vehicle_model"));
                    incident.put("vehicle_color", rs.getString("vehicle_color"));
                    incidents.add(incident);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching all incidents: " + e.getMessage());
        }

        return incidents;
    }

    /**
     * Replace the additional comments of an incident.
     *
     * @param incidentId incident to update
     * @param additionalComments new admin-editable comments
     * @return true if the incident exists and was saved, false otherwise.
     */
    public boolean updateAdditionalComments(long incidentId, String additionalComments) {
        String sql = "UPDATE incidents SET additional_comments = ? WHERE incident_id = ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, additionalComments);
            ps.setLong(2, incidentId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error updating additional comments: " + e.getMessage());
            return false;
        }
    }

    /**
     * Delete an incident by its server-assigned incident_id. Linked photos and
     * offender vehicle rows are removed by the foreign key cascade. The acting
     * user is published as {@code @actor_user_id} for the duration of the delete
     * so database triggers can record who performed it, then cleared.
     *
     * @param incidentId incident to delete
     * @param userID id of the account performing the deletion
     * @return true if a row was deleted, false otherwise.
     */
    public boolean deleteIncident(long incidentId, String userID) {
        String setActor = "SET @actor_user_id = ?";
        String clearActor = "SET @actor_user_id = NULL";
        String sql = "DELETE FROM incidents WHERE incident_id = ?";

        try (Connection conn = getConnection()) {
            try (PreparedStatement actorPs = conn.prepareStatement(setActor)) {
                actorPs.setString(1, userID);
                actorPs.executeUpdate();
            }

            try {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setLong  (1, incidentId);
                    return ps.executeUpdate() > 0;
                }
            } finally {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate(clearActor);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error deleting incident: " + e.getMessage());
            return false;
        }
    }

    /**
     * Count the users registered in the users table.
     *
     * @return the number of users, or 0 if the query fails.
     */
    public long countUsers() {
        String sql = "SELECT COUNT(*) FROM users";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            if (rs.next()) {
                return rs.getLong(1);
            }
            return 0;
        } catch (SQLException e) {
            System.err.println("Error counting users: " + e.getMessage());
            return 0;
        }
    }

    /**
     * Get all incident images for a specific incident_id.
     *
     * @param incidentId incident whose photos to load
     * @return photo rows ordered by image index, or an empty list on failure
     */
    public List<Map<String, Object>> getIncidentPhotos(long incidentId) {
        List<Map<String, Object>> photos = new ArrayList<>();

        String sql = "SELECT image_index, format, image_data, contains_sensitive_data "
                + "FROM incident_photos WHERE incident_id = ? ORDER BY image_index";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setLong(1, incidentId);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> photo = new HashMap<>();
                    photo.put("image_index", rs.getInt("image_index"));
                    photo.put("format", rs.getString("format"));
                    photo.put("photo_data", rs.getBytes("image_data"));
                    photo.put("contains_sensitive_data", rs.getBoolean("contains_sensitive_data"));
                    photos.add(photo);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching incident photos: " + e.getMessage());
        }

        return photos;
    }

    /**
     * Look up an active session by its raw token. Expired sessions and
     * sessions belonging to suspended accounts are ignored.
     *
     * @param sessionId raw session token from the client
     * @return a map with user_id, username_or_email, isAdmin and isSuperadmin,
     *         or null when no valid session matches or the database fails.
     */
    public Map<String, Object> getSession(String sessionId) {
        String sql = "SELECT u.user_id, u.username_or_email, u.is_admin, u.is_superadmin FROM sessions s " +
                "JOIN users u ON s.user_id = u.user_id " +
                "WHERE auth_token_hash = ? AND expires_at > CURRENT_TIMESTAMP AND u.is_suspended = 0";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, sha256Hex(sessionId));

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Map<String, Object> session = new HashMap<>();
                session.put("user_id", rs.getString("user_id"));
                session.put("username_or_email", rs.getString("username_or_email"));
                session.put("isAdmin", rs.getBoolean("is_admin"));
                session.put("isSuperadmin", rs.getBoolean("is_superadmin"));
                return session;
            }
        } catch (SQLException e) {
            System.err.println("Error fetching session: " + e.getMessage());
            return null;
        }
    }

    /**
     * Delete a session, signing that client out.
     *
     * @param sessionId raw session token to remove
     * @return true if a session was deleted
     */
    public boolean deleteSession(String sessionId) {
        String sql = "DELETE FROM sessions WHERE auth_token_hash = ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, sha256Hex(sessionId));
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error deleting session: " + e.getMessage());
            return false;
        }
    }

    /**
     * Sign a user out everywhere except the session that made the request
     * (used after a password change).
     *
     * @param userId account whose other sessions are removed
     * @param keepSessionId raw token of the session to keep
     * @return true if the delete ran, false on a database error
     */
    public boolean deleteOtherSessions(String userId, String keepSessionId) {
        String sql = "DELETE FROM sessions WHERE user_id = ? AND auth_token_hash <> ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, userId);
            ps.setString(2, sha256Hex(keepSessionId));
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.err.println("Error deleting other sessions: " + e.getMessage());
            return false;
        }
    }

    /**
     * Outcome of an account-creation attempt.
     */
    public enum CreateUserResult {
        /** The account was inserted successfully. */
        CREATED,
        /** The username or email is already registered. */
        DUPLICATE,
        /** The insert failed for another reason, such as an unavailable database. */
        ERROR
    }

    /**
     * Look up an account by username or email. Used by the login flow so a
     * user can sign in with either one.
     *
     * @param usernameOrEmail username or email to look up
     * @return the user row, or null when no account matches or the database
     *         cannot be reached.
     */
    public Map<String, Object> findUserByUsernameOrEmail(String usernameOrEmail) {
        String sql = "SELECT user_id, username_or_email, full_name, email, password_hash, is_admin, "
                + "notification_dot_enabled, is_suspended "
                + "FROM users WHERE username_or_email = ? OR email = ? LIMIT 1";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, usernameOrEmail);
            ps.setString(2, usernameOrEmail);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Map<String, Object> user = new HashMap<>();
                user.put("user_id", rs.getString("user_id"));
                user.put("username_or_email", rs.getString("username_or_email"));
                user.put("full_name", rs.getString("full_name"));
                user.put("notification_dot_enabled", rs.getBoolean("notification_dot_enabled"));
                user.put("email", rs.getString("email"));
                user.put("password_hash", rs.getString("password_hash"));
                user.put("is_admin", rs.getBoolean("is_admin"));
                user.put("is_suspended", rs.getBoolean("is_suspended"));
                return user;
            }
        } catch (SQLException e) {
            System.err.println("Error fetching user: " + e.getMessage());
            return null;
        }
    }

    /**
     * Insert a new account. The username and email columns are unique, so a
     * duplicate registration is reported instead of creating a second row.
     *
     * @param userId stable identifier for the new account
     * @param username username chosen at sign-up
     * @param email email address of the new account
     * @param passwordHash already-hashed password
     * @param isAdmin whether the account has administrator privileges
     * @return the creation outcome, including duplicates and errors
     */
    public CreateUserResult createUser(String userId, String username, String email,
                                       String passwordHash, boolean isAdmin) {
        return createUser(userId, username, email, passwordHash, isAdmin, null);
    }

    /**
     * Insert a new account with an optional display name.
     *
     * @param userId stable identifier for the new account
     * @param username username chosen at sign-up
     * @param email email address of the new account
     * @param passwordHash already-hashed password
     * @param isAdmin whether the account has administrator privileges
     * @param fullName display name to save, or null
     * @return the creation outcome, including duplicates and errors
     */
    public CreateUserResult createUser(String userId, String username, String email,
                                       String passwordHash, boolean isAdmin, String fullName) {
        String sql = "INSERT INTO users (user_id, username_or_email, full_name, email, password_hash, is_admin) "
                + "VALUES (?, ?, ?, ?, ?, ?)";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, userId);
            ps.setString(2, username);
            ps.setString(3, fullName);
            ps.setString(4, email);
            ps.setString(5, passwordHash);
            ps.setBoolean(6, isAdmin);
            ps.executeUpdate();
            return CreateUserResult.CREATED;
        } catch (SQLIntegrityConstraintViolationException e) {
            return CreateUserResult.DUPLICATE;
        } catch (SQLException e) {
            System.err.println("Error creating user: " + e.getMessage());
            return CreateUserResult.ERROR;
        }
    }

    /**
     * List all known vehicle makes in alphabetical order.
     *
     * @return make names, or an empty list when the query fails
     */
    public List<String> getAllVehicleMakes() {
        List<String> makes = new ArrayList<>();
        String sql = "SELECT make_name FROM vehicle_makes ORDER BY make_name";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                makes.add(rs.getString("make_name"));
            }
        } catch (SQLException e) {
            System.err.println("Error fetching vehicle makes: " + e.getMessage());
        }

        return makes;
    }

    /**
     * List the models of one make in alphabetical order.
     *
     * @param makeName name of the parent make
     * @return model names, or an empty list when the make is unknown or the query fails
     */
    public List<String> getAllVehicleModels(String makeName) {
        List<String> models = new ArrayList<>();
        String sql = "SELECT vm.model_name FROM vehicle_models vm "
                + "JOIN vehicle_makes vma ON vm.make_id = vma.make_id "
                + "WHERE vma.make_name = ? ORDER BY vm.model_name";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            ps.setString(1, makeName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    models.add(rs.getString("model_name"));
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching vehicle models: " + e.getMessage());
        }

        return models;
    }

    /**
     * Check whether an offender vehicle has any data worth persisting.
     *
     * @param vehicle vehicle reported with an incident
     * @return true if at least one vehicle field is non-empty
     */
    private static boolean hasVehicleData(OffenderVehicle vehicle) {
        return !vehicle.getLicensePlate().isEmpty()
                || !vehicle.getStateOrRegion().isEmpty()
                || !vehicle.getVehicleMake().isEmpty()
                || !vehicle.getVehicleModel().isEmpty()
                || !vehicle.getVehicleColor().isEmpty();
    }

    /**
     * Hash a value with SHA-256 so raw session tokens are never stored.
     *
     * @param value text to hash
     * @return lowercase hex digest
     */
    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Roll back a transaction, suppressing any error from the rollback itself. */
    private static void rollbackQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
                // nothing we can do here
            }
        }
    }

    /**
     * Update the username (username_or_email) for the given user id.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true if a row was updated
     */
    public boolean updateUsername(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Set the username_or_email column for one account.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean updateUserUsername(String userId, String newUsername) {
        String sql = "UPDATE users SET username_or_email = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newUsername);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error updating username: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #updateUserUsername(String, String)}.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean setUsername(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Alias for {@link #updateUserUsername(String, String)}.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean renameUser(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Alias for {@link #updateUserUsername(String, String)}.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean updateAccountUsername(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Alias for {@link #updateUserUsername(String, String)}.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean updateUserName(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Alias for {@link #updateUserUsername(String, String)}.
     *
     * @param userId account to update
     * @param newUsername new username
     * @return true when a row was updated
     */
    public boolean updateUser(String userId, String newUsername) {
        return updateUserUsername(userId, newUsername);
    }

    /**
     * Read the display name (full_name) of an account.
     *
     * @param userId account to look up
     * @return the display name, or an empty string when none is set
     */
    public String getFullName(String userId) {
        String sql = "SELECT full_name FROM users WHERE user_id = ? LIMIT 1";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getString("full_name") != null) {
                    return rs.getString("full_name");
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching full name: " + e.getMessage());
        }
        return "";
    }

    /**
     * Update the display name (full_name) for the given user id.
     *
     * @param userId account to update
     * @param newFullName new display name
     * @return true if a row was updated
     */
    public boolean updateFullName(String userId, String newFullName) {
        return updateUserFullName(userId, newFullName);
    }

    /**
     * Set the display name (full_name) for one account.
     *
     * @param userId account to update
     * @param newFullName new display name
     * @return true when a row was updated
     */
    public boolean updateUserFullName(String userId, String newFullName) {
        String sql = "UPDATE users SET full_name = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newFullName);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error updating full name: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #updateUserFullName(String, String)}.
     *
     * @param userId account to update
     * @param newFullName new display name
     * @return true when a row was updated
     */
    public boolean setFullName(String userId, String newFullName) {
        return updateUserFullName(userId, newFullName);
    }

    /**
     * Alias for {@link #updateUserFullName(String, String)}.
     *
     * @param userId account to update
     * @param newFullName new display name
     * @return true when a row was updated
     */
    public boolean updateAccountFullName(String userId, String newFullName) {
        return updateUserFullName(userId, newFullName);
    }

    /**
     * Alias for {@link #updateUserFullName(String, String)}.
     *
     * @param userId account to update
     * @param newFullName new display name
     * @return true when a row was updated
     */
    public boolean changeFullName(String userId, String newFullName) {
        return updateUserFullName(userId, newFullName);
    }

    /**
     * Update the password hash for the given user id.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true if a row was updated
     */
    public boolean updatePassword(String userId, String passwordHash) {
        return updatePasswordHash(userId, passwordHash);
    }

    /**
     * Replace the stored password hash for one account.
     * Callers must hash the new password first; this method does not check the current password.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true when a row was updated
     */
    public boolean updatePasswordHash(String userId, String passwordHash) {
        String sql = "UPDATE users SET password_hash = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, passwordHash);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error updating password: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #updatePasswordHash(String, String)}.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true when a row was updated
     */
    public boolean setPassword(String userId, String passwordHash) {
        return updatePasswordHash(userId, passwordHash);
    }

    /**
     * Alias for {@link #updatePasswordHash(String, String)}.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true when a row was updated
     */
    public boolean updateAccountPassword(String userId, String passwordHash) {
        return updatePasswordHash(userId, passwordHash);
    }

    /**
     * Alias for {@link #updatePasswordHash(String, String)}.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true when a row was updated
     */
    public boolean changePassword(String userId, String passwordHash) {
        return updatePasswordHash(userId, passwordHash);
    }

    /**
     * Alias for {@link #updatePasswordHash(String, String)}.
     *
     * @param userId account to update
     * @param passwordHash new hashed password
     * @return true when a row was updated
     */
    public boolean updateUserPassword(String userId, String passwordHash) {
        return updatePasswordHash(userId, passwordHash);
    }

    /**
     * Create a notification for an account.
     *
     * @param userId account to notify
     * @param message notification text
     * @param type notification category, defaulting to "info"
     * @return true when the notification was inserted
     */
    public boolean createNotification(String userId, String message, String type) {
        String sql = "INSERT INTO notifications (user_id, message, type, is_viewed) VALUES (?, ?, ?, 0)";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            ps.setString(2, message);
            ps.setString(3, type == null ? "info" : type);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error creating notification: " + e.getMessage());
            return false;
        }
    }

    /**
     * Add an informational notification for an account.
     *
     * @param userId account to notify
     * @param message notification text
     * @return true when the notification was inserted
     */
    public boolean addNotification(String userId, String message) {
        return createNotification(userId, message, "info");
    }

    /**
     * Get one account's notifications, newest first. Each row also exposes
     * {@code viewed} and {@code seen} flags for the settings page.
     *
     * @param userId account whose notifications to load
     * @return notification rows, or an empty list when the query fails
     */
    public List<Map<String, Object>> getNotificationsByUser(String userId) {
        List<Map<String, Object>> notifications = new ArrayList<>();
        String sql = "SELECT notification_id, message, type, is_viewed, created_at "
                + "FROM notifications WHERE user_id = ? ORDER BY created_at DESC, notification_id DESC";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> notification = new HashMap<>();
                    notification.put("notification_id", rs.getLong("notification_id"));
                    notification.put("message", rs.getString("message"));
                    notification.put("type", rs.getString("type"));
                    notification.put("is_viewed", rs.getBoolean("is_viewed"));
                    notification.put("viewed", rs.getBoolean("is_viewed"));
                    notification.put("seen", rs.getBoolean("is_viewed"));
                    notification.put("created_at", rs.getTimestamp("created_at"));
                    notifications.add(notification);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching notifications: " + e.getMessage());
        }
        return notifications;
    }

    /**
     * Alias for {@link #getNotificationsByUser(String)}.
     *
     * @param userId account whose notifications to load
     * @return notification rows, or an empty list when the query fails
     */
    public List<Map<String, Object>> getNotifications(String userId) {
        return getNotificationsByUser(userId);
    }

    /**
     * Mark a single notification as viewed.
     *
     * @param notificationId notification to update
     * @return true when a row was updated
     */
    public boolean markNotificationViewed(long notificationId) {
        String sql = "UPDATE notifications SET is_viewed = 1 WHERE notification_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, notificationId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error marking notification viewed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #markNotificationViewed(long)}.
     *
     * @param notificationId notification to update
     * @return true when a row was updated
     */
    public boolean markNotificationSeen(long notificationId) {
        return markNotificationViewed(notificationId);
    }

    /**
     * Mark every notification for an account as viewed.
     *
     * @param userId account whose notifications to update
     * @return true unless the query failed
     */
    public boolean markAllNotificationsViewed(String userId) {
        String sql = "UPDATE notifications SET is_viewed = 1 WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.err.println("Error marking notifications viewed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #markAllNotificationsViewed(String)}.
     *
     * @param userId account whose notifications to update
     * @return true unless the query failed
     */
    public boolean markAllNotificationsSeen(String userId) {
        return markAllNotificationsViewed(userId);
    }

    /**
     * Delete a notification by its id.
     *
     * @param notificationId notification to delete
     * @return true when a row was deleted
     */
    public boolean deleteNotification(long notificationId) {
        String sql = "DELETE FROM notifications WHERE notification_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, notificationId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error deleting notification: " + e.getMessage());
            return false;
        }
    }

    /**
     * Delete a notification only if it belongs to the given account.
     *
     * @param userId expected owner of the notification
     * @param notificationId notification to delete
     * @return true when a row was deleted
     */
    public boolean deleteNotification(String userId, long notificationId) {
        String sql = "DELETE FROM notifications WHERE notification_id = ? AND user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, notificationId);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error deleting notification: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #deleteNotification(long)}.
     *
     * @param notificationId notification to delete
     * @return true when a row was deleted
     */
    public boolean removeNotification(long notificationId) {
        return deleteNotification(notificationId);
    }

    /**
     * Alias for {@link #deleteNotification(String, long)}.
     *
     * @param userId expected owner of the notification
     * @param notificationId notification to delete
     * @return true when a row was deleted
     */
    public boolean removeNotification(String userId, long notificationId) {
        return deleteNotification(userId, notificationId);
    }

    /**
     * Check whether an account has any notification that is not viewed.
     *
     * @param userId account to check
     * @return true if at least one unread notification exists
     */
    public boolean hasUnreadNotifications(String userId) {
        String sql = "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND is_viewed = 0";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1) > 0;
                }
            }
        } catch (SQLException e) {
            System.err.println("Error checking unread notifications: " + e.getMessage());
        }
        return false;
    }

    /**
     * Alias for {@link #hasUnreadNotifications(String)}.
     *
     * @param userId account to check
     * @return true if at least one unread notification exists
     */
    public boolean hasUnseenNotifications(String userId) {
        return hasUnreadNotifications(userId);
    }

    /**
     * Read the notification-dot preference for an account.
     *
     * @param userId account to check
     * @return the saved preference, or true when it cannot be read
     */
    public boolean isNotificationDotEnabled(String userId) {
        String sql = "SELECT notification_dot_enabled FROM users WHERE user_id = ? LIMIT 1";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getBoolean(1);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error fetching notification dot setting: " + e.getMessage());
        }
        return true;
    }

    /**
     * Enable or disable the unread notification dot for an account.
     *
     * @param userId account to update
     * @param enabled whether the dot should be shown
     * @return true when a row was updated
     */
    public boolean updateNotificationDotEnabled(String userId, boolean enabled) {
        String sql = "UPDATE users SET notification_dot_enabled = ? WHERE user_id = ?";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, enabled);
            ps.setString(2, userId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("Error updating notification dot setting: " + e.getMessage());
            return false;
        }
    }

    /**
     * Alias for {@link #updateNotificationDotEnabled(String, boolean)}.
     *
     * @param userId account to update
     * @param enabled whether the dot should be shown
     * @return true when a row was updated
     */
    public boolean setNotificationDotEnabled(String userId, boolean enabled) {
        return updateNotificationDotEnabled(userId, enabled);
    }

    /**
     * List the user ids of all admin accounts.
     *
     * @return admin ids, or an empty list when the query fails
     */
    public List<String> getAdminUserIds() {
        List<String> ids = new ArrayList<>();
        String sql = "SELECT user_id FROM users WHERE is_admin = 1";
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getString("user_id"));
            }
        } catch (SQLException e) {
            System.err.println("Error fetching admin users: " + e.getMessage());
        }
        return ids;
    }

    /**
     * Alias for {@link #getAdminUserIds()}.
     *
     * @return admin ids, or an empty list when the query fails
     */
    public List<String> getAdmins() {
        return getAdminUserIds();
    }

    /**
     * SQL condition and its parameters for the Account Management search and filters.
     *
     * @param where condition starting with " WHERE"; built only from fixed SQL fragments
     * @param params values for the condition's placeholders, in order
     */
    record AccountFilter(String where, List<String> params) {
    }

    /**
     * Build the condition for the Account Management search and filters.
     *
     * <p>The search matches part of the username, display name or email; the
     * column collation makes it case-insensitive. Unknown role or status values
     * add no condition, so only the listed values can change the query.</p>
     *
     * @param query search text, already trimmed; empty or null for no search
     * @param role "user", "admin" or "superadmin"; anything else for every role
     * @param status "active" or "suspended"; anything else for every status
     * @return the condition and its parameters
     */
    static AccountFilter accountFilter(String query, String role, String status) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<String> params = new ArrayList<>();

        if (query != null && !query.isEmpty()) {
            where.append(" AND (username_or_email LIKE ? OR full_name LIKE ? OR email LIKE ?)");
            String pattern = "%" + escapeLike(query) + "%";
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }

        // Roles are exclusive, matching the Role column: the Superadmin is not also listed as an Admin
        if ("superadmin".equals(role)) {
            where.append(" AND is_superadmin = 1");
        } else if ("admin".equals(role)) {
            where.append(" AND is_admin = 1 AND is_superadmin IS NULL");
        } else if ("user".equals(role)) {
            where.append(" AND is_admin = 0");
        }

        if ("active".equals(status)) {
            where.append(" AND is_suspended = 0");
        } else if ("suspended".equals(status)) {
            where.append(" AND is_suspended = 1");
        }
        return new AccountFilter(where.toString(), params);
    }

    /**
     * Escape LIKE wildcards so search text is matched literally ("50%" finds "50%",
     * not every name starting with "50"). Backslash is MySQL's default LIKE escape.
     */
    static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Count the accounts matching the Account Management search and filters.
     *
     * @param query search text, already trimmed; empty for no search
     * @param role role filter, see {@link #accountFilter}
     * @param status status filter, see {@link #accountFilter}
     * @return the number of matching accounts, or -1 when the query fails
     */
    public long countUserAccounts(String query, String role, String status) {
        AccountFilter filter = accountFilter(query, role, status);
        String sql = "SELECT COUNT(*) FROM users" + filter.where();

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            for (int i = 0; i < filter.params().size(); i++) {
                ps.setString(i + 1, filter.params().get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
                return 0;
            }
        } catch (SQLException e) {
            System.err.println("Error counting user accounts: " + e.getMessage());
            return -1;
        }
    }

    /**
     * List one page of accounts matching the Account Management search and filters,
     * sorted by display name A to Z (the full name when set, otherwise the username).
     *
     * <p>Only display fields are selected; password hashes and sessions are never
     * read. {@code user_id} breaks ties so paging is stable.</p>
     *
     * @param query search text, already trimmed; empty for no search
     * @param role role filter, see {@link #accountFilter}
     * @param status status filter, see {@link #accountFilter}
     * @param limit maximum number of rows to return
     * @param offset number of rows to skip
     * @return account rows, or null when the query fails (an empty list means no matches)
     */
    public List<Map<String, Object>> getUserAccounts(String query, String role, String status,
                                                     int limit, int offset) {
        AccountFilter filter = accountFilter(query, role, status);
        String sql = "SELECT user_id, username_or_email, full_name, email, is_admin, is_superadmin, "
                + "is_suspended, created_at FROM users" + filter.where()
                + " ORDER BY COALESCE(NULLIF(TRIM(full_name), ''), username_or_email) ASC, user_id ASC"
                + " LIMIT ? OFFSET ?";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            int index = 1;
            for (String param : filter.params()) {
                ps.setString(index, param);
                index++;
            }
            ps.setInt(index, limit);
            ps.setInt(index + 1, offset);

            List<Map<String, Object>> accounts = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> account = new HashMap<>();
                    account.put("user_id", rs.getString("user_id"));
                    account.put("username_or_email", rs.getString("username_or_email"));
                    account.put("full_name", rs.getString("full_name"));
                    account.put("email", rs.getString("email"));
                    account.put("is_admin", rs.getBoolean("is_admin"));
                    // NULL for everyone but the Superadmin; getBoolean reads NULL as false
                    account.put("is_superadmin", rs.getBoolean("is_superadmin"));
                    account.put("is_suspended", rs.getBoolean("is_suspended"));
                    Timestamp createdAt = rs.getTimestamp("created_at");
                    if (createdAt != null) {
                        account.put("created_at", createdAt.toInstant());
                    }
                    accounts.add(account);
                }
            }
            return accounts;
        } catch (SQLException e) {
            System.err.println("Error fetching user accounts: " + e.getMessage());
            return null;
        }
    }

    /** Outcome of a role change or suspension from the Account Management page. */
    public enum AccountChangeResult {
        /** The account now has the requested role or status. */
        CHANGED,
        /** Nothing changed: the account is missing, is the Superadmin, or is the acting admin's own. */
        REFUSED,
        /** The database could not be reached or rejected the change. */
        ERROR
    }

    /**
     * Grants or removes admin access. The safeguards are part of the statement itself,
     * so checking and changing happen at once: the Superadmin ({@code is_superadmin}
     * is NULL for everyone else) and the acting admin's own account never match.
     */
    static final String UPDATE_ROLE_SQL =
            "UPDATE users SET is_admin = ? WHERE user_id = ? AND user_id <> ? AND is_superadmin IS NULL";

    /** Suspends or restores an account, with the same safeguards as {@link #UPDATE_ROLE_SQL}. */
    static final String UPDATE_SUSPENDED_SQL =
            "UPDATE users SET is_suspended = ? WHERE user_id = ? AND user_id <> ? AND is_superadmin IS NULL";

    /**
     * Grant or remove admin access for an account from the Account Management page.
     * The {@code log_user_changes} trigger logs it and signs the account out, so the
     * new role applies at its next sign-in.
     *
     * @param actorUserId id of the admin making the change
     * @param targetUserId id of the account to change
     * @param admin true to grant admin access, false to make the account a regular user
     * @return CHANGED, REFUSED when the safeguards matched no row, or ERROR
     */
    public AccountChangeResult updateUserRole(String actorUserId, String targetUserId, boolean admin) {
        return updateAccountFlag(UPDATE_ROLE_SQL, actorUserId, targetUserId, admin, "changing user role");
    }

    /**
     * Suspend or restore an account from the Account Management page. A suspended
     * account cannot sign in, and the {@code log_user_changes} trigger logs the change
     * and ends the account's sessions when suspending.
     *
     * @param actorUserId id of the admin making the change
     * @param targetUserId id of the account to change
     * @param suspended true to suspend, false to restore access
     * @return CHANGED, REFUSED when the safeguards matched no row, or ERROR
     */
    public AccountChangeResult updateUserSuspended(String actorUserId, String targetUserId, boolean suspended) {
        return updateAccountFlag(UPDATE_SUSPENDED_SQL, actorUserId, targetUserId, suspended, "suspending user");
    }

    /**
     * Run one of the account updates above with the acting admin published as
     * {@code @actor_user_id}, so the {@code log_user_changes} trigger records who made
     * the change. The Superadmin and the acting admin's own account never match the
     * update; {@code protect_superadmin_update} guards the Superadmin as well.
     *
     * @param sql update taking (flag, target id, actor id)
     * @param actorUserId id of the admin making the change
     * @param targetUserId id of the account to change
     * @param value new value of the flag
     * @param description what is being done, for the error log
     * @return CHANGED, REFUSED when no row matched, or ERROR
     */
    private AccountChangeResult updateAccountFlag(String sql, String actorUserId, String targetUserId,
                                                  boolean value, String description) {
        String setActor = "SET @actor_user_id = ?";
        String clearActor = "SET @actor_user_id = NULL";

        try (Connection conn = getConnection()) {
            try (PreparedStatement actorPs = conn.prepareStatement(setActor)) {
                actorPs.setString(1, actorUserId);
                actorPs.executeUpdate();
            }

            try {
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setBoolean(1, value);
                    ps.setString(2, targetUserId);
                    ps.setString(3, actorUserId);
                    if (ps.executeUpdate() > 0) {
                        return AccountChangeResult.CHANGED;
                    }
                    return AccountChangeResult.REFUSED;
                }
            } finally {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate(clearActor);
                }
            }
        } catch (SQLException e) {
            System.err.println("Error " + description + ": " + e.getMessage());
            return AccountChangeResult.ERROR;
        }
    }

    /** Close a database connection, suppressing any SQL error. */
    private static void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // nothing we can do here
            }
        }
    }
}
