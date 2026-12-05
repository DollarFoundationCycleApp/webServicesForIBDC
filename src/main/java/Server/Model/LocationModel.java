package Server.Model;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Repository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.annotation.PostConstruct;

/**
 * Repository of US city coordinates used for location lookup.
 *
 * <p>The bundled {@code USCities1000.txt} file is loaded once at startup and
 * sorted by population so autocomplete suggestions are ranked by prominence.</p>
 */
@Repository
public class LocationModel {

    /**
     * A bundled city with its display name, population, and coordinates.
     *
     * @param name display name in "city, state" form
     * @param pop population used to rank autocomplete results
     * @param latitude city latitude
     * @param longitude city longitude
     */
    record City(String name, int pop, double latitude, double longitude) {}

    /** All bundled cities, ordered by descending population. */
    private static final List<City> cities = new ArrayList<>();

    /**
     * Load and sort the bundled city list when the Spring context starts.
     * A missing or malformed resource leaves the list empty.
     */
    @PostConstruct
    void loadCities() {
        // Load every city in USCities1000.txt (sorted by population below for autocomplete ranking)
        InputStream file = getClass().getResourceAsStream("/USCities1000.txt");
        if (file == null) {
            System.out.println("USCities1000.txt not found on the classpath; city lookup and autocomplete are disabled");
            return;
        }
        try (var in = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {

            String line;
            int lineNumber = 0;
            while ((line = in.readLine()) != null) {
                lineNumber++;
                String[] l = line.split("\t");
                // One malformed line is skipped instead of stopping the whole load
                if (l.length < 15) {
                    System.out.println("Skipping USCities1000.txt line " + lineNumber + ": expected 15+ columns, found " + l.length);
                    continue;
                }
                try {
                    String city = l[1];
                    String state = l[10];
                    int pop = Integer.parseInt(l[14]);
                    double latitude = Double.parseDouble(l[4]);
                    double longitude = Double.parseDouble(l[5]);
                    cities.add(new City(city + ", "+ state, pop, latitude, longitude));
                } catch (NumberFormatException e) {
                    System.out.println("Skipping USCities1000.txt line " + lineNumber + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            System.out.println("Failed to load Cities1000! " + e);
        }
        cities.sort(Comparator.comparingInt(City::pop).reversed());
    }

    /**
     * Suggest up to eight city names containing the given text.
     *
     * @param q case-insensitive search text from the autocomplete field
     * @return matching city names ordered by population, or an empty list
     */
    public static List<String> filterCities(String q) {
        return cities.stream()
            .filter(c -> c.name().toLowerCase().contains(q.toLowerCase()))
            .limit(8)
            .map(City::name)
            .toList();
    }

    // Fall back if api fails to get a loaction
    /**
     * Find the bundled city closest to a coordinate using the haversine formula.
     *
     * @param latitude latitude of the point to resolve
     * @param longitude longitude of the point to resolve
     * @return "city, state" label of the nearest city, or an empty string if none is loaded
     */
    public static String nearestCity(double latitude, double longitude) {
        City closestCity = null;
        double closestDist = Double.MAX_VALUE;
        
        for (City c : cities) {
           double changeLat = Math.toRadians(c.latitude() - latitude);
           double changeLong = Math.toRadians(c.longitude() - longitude);
           double dist = 3958.8 * 2 * Math.asin(Math.sqrt(
                Math.pow(Math.sin(changeLat / 2), 2) +
                Math.cos(Math.toRadians(latitude)) * Math.cos(Math.toRadians(c.latitude())) *
                Math.pow(Math.sin(changeLong / 2), 2)
           ));

           if (dist < closestDist) {
                closestDist = dist;
                closestCity = c;            
           }
        }
        return closestCity == null ? "" : closestCity.name();
    }

    // Shared client so each incident insert doesn't build a new connection pool
    /** Shared HTTP client used for reverse-geocoding requests. */
    private static final HttpClient GEOCODER_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();

    /**
     * Resolve coordinates to a "city, state" label using the US Census geocoder.
     * Falls back to the nearest bundled city when the service is unavailable.
     *
     * @param latitude location latitude
     * @param longitude location longitude
     * @return formatted city and state, or an empty string if no city is known
     */
    public static String getCityState(double latitude, double longitude) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://geocoding.geo.census.gov/geocoder/geographies/coordinates?x=" + longitude + "&y=" + latitude + "&benchmark=4&vintage=4&format=json"))
                .timeout(Duration.ofSeconds(5))
                .build();
            HttpResponse<String> response = GEOCODER_CLIENT.send(request, BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                System.out.println("Geocoder HTTP error " + response.statusCode() + ", using nearest city");
                return nearestCity(latitude, longitude);
            }

            JSONObject geographies = new JSONObject(response.body())
                .getJSONObject("result")
                .getJSONObject("geographies");

            JSONArray places = geographies.optJSONArray("Incorporated Places");
            JSONArray states = geographies.optJSONArray("States");

            // Unincorporated/rural points have no place; outside the US has no state
            if (places == null || places.isEmpty() || states == null || states.isEmpty()) {
                return nearestCity(latitude, longitude);
            }

            String city = places.getJSONObject(0).getString("BASENAME");
            String state = states.getJSONObject(0).getString("STUSAB");
            return city + ", " + state;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.out.println("Geocoder interrupted, using nearest city");
            return nearestCity(latitude, longitude);
        } catch (Exception e) {
            System.out.println("Error getting location: " + e.getMessage() + ", using nearest city");
            return nearestCity(latitude, longitude);
        }
    }
}
