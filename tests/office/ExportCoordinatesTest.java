package com.routeviewer.maplibre;

import java.util.Locale;

public final class ExportCoordinatesTest {
    private static final String ADDRESS = "100 Example Street, Example Town, MA 01000";
    private static int checks;

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }

    private static void checkStop(String input, double lat, double lon,
                                  String expectedAddress, double expectedLat, double expectedLon) {
        OfficeExportCoordinates.Stop output = OfficeExportCoordinates.forStop(input, lat, lon);
        check(output.address.equals(expectedAddress), "address: " + output.address);
        check(output.lat == expectedLat && output.lon == expectedLon, "numeric stop coordinate");
        OfficeExportCoordinates.Stop second = OfficeExportCoordinates.forStop(output.address, output.lat, output.lon);
        check(second.address.equals(output.address) && second.lat == output.lat && second.lon == output.lon,
            "re-export idempotence");
    }

    private static void invalid(double lat, double lon) {
        try {
            OfficeExportCoordinates.forStop(ADDRESS, lat, lon);
            throw new AssertionError("accepted invalid coordinates");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    public static void main(String[] args) {
        Locale.setDefault(Locale.FRANCE);
        checkStop(ADDRESS, 42.1234567, -72.98765100000002,
            ADDRESS, 42.12346, -72.98765);
        checkStop(ADDRESS + "¥42.1234567,-72.98765100000002", 42.1234567, -72.98765100000002,
            ADDRESS + "¥42.12346,-72.98765", 42.12346, -72.98765);
        checkStop(ADDRESS + " • 42.1111111,-72.111111", 42.605, -72.3,
            ADDRESS + " • 42.60500,-72.30000", 42.605, -72.3);
        checkStop(ADDRESS + " • rear shed", 42.605, -72.3,
            ADDRESS + " • rear shed", 42.605, -72.3);
        checkStop(ADDRESS + " Lot 3 • 4.2e1, -7.2e1", 42.00501, -72.00001,
            ADDRESS + " Lot 3 • 42.00501,-72.00001", 42.00501, -72.00001);
        checkStop(ADDRESS + " • 1234,5678", 42.605, -72.3,
            ADDRESS + " • 1234,5678", 42.605, -72.3);
        checkStop(ADDRESS + " • 42.12345,-72.00000", 42.12345, -72,
            ADDRESS + " • 42.12345,-72.00000", 42.12345, -72);
        checkStop(ADDRESS + "¥42.123456,-72.123456", 42.000004, -72.999996,
            ADDRESS + "¥42.00000,-73.00000", 42, -73);
        invalid(Double.NaN, -72);
        invalid(42, Double.POSITIVE_INFINITY);
        invalid(91, -72);
        invalid(42, -181);
        System.out.println("Office export coordinate regression: " + checks + " checks passed");
    }
}
