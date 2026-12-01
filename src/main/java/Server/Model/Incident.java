package Server.Model;

import java.time.LocalDateTime;

/**
 * Immutable incident details shared by the web views and the database layer.
 *
 * <p>Coordinates come from the mobile app, while {@code licensePlate},
 * {@code driverInformation}, and {@code imageId} may be stripped for sensitive
 * reports. {@link #hideInfo(Incident)} creates the anonymized copy.</p>
 *
 * @param incidentId server-assigned id that links incidents to photos and vehicles
 * @param latitude GPS latitude of the incident
 * @param longitude GPS longitude of the incident
 * @param location display label in "city, state" form
 * @param licensePlate reported license plate, or null for sensitive reports
 * @param imageId identifier used to fetch an incident photo, or null when hidden
 * @param injurySeverity reported injury severity
 * @param driverPresent whether the driver remained at the scene
 * @param driverInformation driver details, or null for sensitive reports
 * @param extraComment extra free-text notes, or null when hidden
 * @param vehicleMake vehicle make
 * @param vehicleModel vehicle model
 * @param vehicleColor vehicle color
 * @param vehicleYear vehicle model year
 * @param createdTime incident timestamp in UTC
 * @param hideInfo whether sensitive fields should be omitted
 * @param additionalComments admin-editable comments visible to all users
 */
public record Incident(
        String incidentId,
        double latitude,
        double longitude,
        String location,
        String licensePlate,
        String imageId,
        String injurySeverity,
        boolean driverPresent,
        String driverInformation,
        String extraComment,
        String vehicleMake,
        String vehicleModel,
        String vehicleColor,
        int vehicleYear,
        LocalDateTime createdTime,
        boolean hideInfo,
        String additionalComments) {

        /**
         * Create an incident with no admin comments yet.
         *
         * @param incidentId server-assigned incident id
         * @param latitude GPS latitude
         * @param longitude GPS longitude
         * @param location display location
         * @param licensePlate reported license plate
         * @param imageId incident photo id
         * @param injurySeverity reported injury severity
         * @param driverPresent whether the driver was present
         * @param driverInformation driver details
         * @param extraComment extra free-text notes
         * @param vehicleMake vehicle make
         * @param vehicleModel vehicle model
         * @param vehicleColor vehicle color
         * @param vehicleYear vehicle model year
         * @param createdTime incident timestamp
         * @param hideInfo whether sensitive fields are hidden
         */
        public Incident(String incidentId, double latitude, double longitude, String location,
                        String licensePlate, String imageId, String injurySeverity,
                        boolean driverPresent, String driverInformation, String extraComment,
                        String vehicleMake, String vehicleModel, String vehicleColor,
                        int vehicleYear, LocalDateTime createdTime, boolean hideInfo) {
                this(incidentId, latitude, longitude, location, licensePlate, imageId, injurySeverity, driverPresent,
                        driverInformation, extraComment, vehicleMake, vehicleModel, vehicleColor, vehicleYear,
                        createdTime, hideInfo, "");
        }

        /**
         * Return a copy with sensitive fields removed when {@code hideInfo} is set.
         *
         * <p>Location, vehicle details, timestamps, and {@code additionalComments}
         * stay visible: they are shared between all users.</p>
         *
         * @param incident incident to anonymize
         * @return an anonymized copy, or an equivalent copy when already hidden
         */
        public static Incident hideInfo(Incident incident) {
                boolean hidden = incident.hideInfo();
                return new Incident(
                        incident.incidentId(), incident.latitude(), incident.longitude(), incident.location(),
                        hidden ? null : incident.licensePlate(), hidden ? null : incident.imageId(),
                        incident.injurySeverity(), incident.driverPresent(),
                        hidden ? null : incident.driverInformation(), hidden ? null : incident.extraComment(),
                        incident.vehicleMake(), incident.vehicleModel(), incident.vehicleColor(),
                        incident.vehicleYear(), incident.createdTime(), incident.hideInfo(),
                        incident.additionalComments());
        }

}
