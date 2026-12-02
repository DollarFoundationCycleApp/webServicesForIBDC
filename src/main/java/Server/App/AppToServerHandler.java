package Server.App;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

import IBDCServer.Server.IBDCServerV021.*;
import IBDCServer.Server.IBDCServerV021.AppToServer;
import IBDCServer.Server.IBDCServerV021.Incident;
import IBDCServer.Server.IBDCServerV021.IncidentPhoto;
import IBDCServer.Server.IBDCServerV021.OffenderVehicle;
import IBDCServer.Server.IBDCServerV021.ServerErrorResponse;
import IBDCServer.Server.IBDCServerV021.ServerToApp;
import IBDCServer.Server.IBDCServerV021.SubmitIncidentRequest;
import IBDCServer.Server.IBDCServerV021.SubmitIncidentResponse;
import IBDCServer.Server.IBDCServerV021.UserAuthRequest;
import IBDCServer.Server.IBDCServerV021.UserAuthResponse;
import Server.Controller.AuthenticationController;
import Server.Model.DatabaseCommunicationContext;

/**
 * Handles the mobile app's length-delimited protobuf protocol.
 *
 * <p>Each {@link AppToServer} message read from the input stream produces one
 * {@link ServerToApp} reply on the output stream. The loop ends when the client
 * closes the stream ({@code parseDelimitedFrom} returns null). Unsupported
 * payloads receive an error response; unexpected failures are logged and end
 * the session for that client.</p>
 */
public class AppToServerHandler {

    /**
     * Create the handler. All protocol processing is done by static methods.
     */
    public AppToServerHandler() {
    }

    /**
     * Process app requests from one client until its stream closes.
     *
     * @param in stream of length-delimited {@link AppToServer} messages
     * @param out stream that receives length-delimited {@link ServerToApp} replies
     * @param clientID identifier used in error logs
     * @param db database context, or null for demo-only authentication
     */
    public static void handleAppToServer(InputStream in, OutputStream out, int clientID,
                                         DatabaseCommunicationContext db) {
        AppToServer request;
        try {        
            while ((request = AppToServer.parseDelimitedFrom(in)) != null) {
                ServerToApp.Builder response = ServerToApp.newBuilder();

                switch (request.getPayloadCase()) {
                    case SUBMIT_INCIDENT_REQUEST:
                        SubmitIncidentRequest submitRequest = request.getSubmitIncidentRequest();
                        response = handleIncidentSubmission(submitRequest, db);
                        break;
                    case USER_AUTH_REQUEST:
                        UserAuthRequest authRequest = request.getUserAuthRequest();
                        response = handleUserAuthentication(authRequest, db);
                        break;
                    default:
                        response.setErrorResponse(ServerErrorResponse.newBuilder()
                                .setErrorCode(400)
                                .setErrorMessage("Unknown request type")
                                .build())
                                .build();
                        break;
                }
                    response.build().writeDelimitedTo(out);
                    out.flush();
            }
        } catch (Exception e) {
            System.err.println("Error processing request from client " + clientID + ": " + e.getMessage());
        }
    }

    /**
     * Store a submitted incident with its photos and offender vehicle, then
     * build the corresponding {@link SubmitIncidentResponse}.
     *
     * @param request incident data sent by the app
     * @param db database context, or null to report a failed submission
     * @return a response builder containing success, server incident id, message, and timestamp
     */
    private static ServerToApp.Builder handleIncidentSubmission(SubmitIncidentRequest request,
                                                                DatabaseCommunicationContext db) {
        ServerToApp.Builder response = ServerToApp.newBuilder();

        // TODO: verify the sender's session token before trusting userId; any client can currently
        //  submit incidents under another user's id. Deferred while incident submission is in testing.
        String userId = request.getUserId();
        Incident incident = request.getIncident();
        List<IncidentPhoto> photos = request.getPhotosList();
        OffenderVehicle offenderVehicle = request.hasVehicleInfo() ? request.getVehicleInfo() : null;

        long serverIncidentId = 0;
        if (db != null) {
            serverIncidentId = db.storeIncident(userId, incident, photos, offenderVehicle);
        }

        boolean success = serverIncidentId > 0;
        response.setSubmitIncidentResponse(SubmitIncidentResponse.newBuilder()
                .setSuccess(success)
                .setServerIncidentId(serverIncidentId)
                .setMessage(success
                        ? "Incident submitted successfully"
                        : "Failed to store incident")
                .setTimestampMs(System.currentTimeMillis())
                .build());

        return response;
    }

    /**
     * Authenticate an app user from a pre-hashed password or token and build
     * the corresponding {@link UserAuthResponse}.
     *
     * @param request credentials sent by the app
     * @param db database context used for the lookup
     * @return a response builder with authentication result, user id, session token, and admin flag
     */
    private static ServerToApp.Builder handleUserAuthentication(UserAuthRequest request,
                                                                DatabaseCommunicationContext db) {
        ServerToApp.Builder response = ServerToApp.newBuilder();

        String username = request.getUsernameOrEmail();
        String token = request.getAuthTokenOrHash();

        String sessionToken = AuthenticationController.authenticateUserHash(db, username, token);
        AuthenticationController.Session session = AuthenticationController.getSession(db, sessionToken);

        response.setUserAuthResponse(UserAuthResponse.newBuilder()
                .setAuthenticated(session != null)
                .setUserId(session != null ? session.userId() : "")
                .setSessionToken(sessionToken != null ? sessionToken : "")
                .setIsAdmin(session != null && session.isAdmin()));

        return response;
    }
}
