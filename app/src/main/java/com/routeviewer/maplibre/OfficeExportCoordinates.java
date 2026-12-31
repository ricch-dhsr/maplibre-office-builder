package com.routeviewer.maplibre;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only used at the final export boundary: never change the live route or database. */
final class OfficeExportCoordinates {
    private static final String NUMBER = "[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?";
    private static final Pattern TRAILING_PAIR = Pattern.compile(
        "[¥•][ \\t]*(" + NUMBER + ")[ \\t]*,[ \\t]*(" + NUMBER + ")[ \\t]*$");

    static final class Stop {
        final String address;
        final double lat, lon;
        Stop(String address, double lat, double lon) {
            this.address = address;
            this.lat = lat;
            this.lon = lon;
        }
    }

    private static boolean valid(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
            && Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
    }

    static Stop forStop(String address, double lat, double lon) {
        if (!valid(lat, lon)) throw new IllegalArgumentException("Invalid final delivery coordinates");
        // Use the same fixed, locale-independent representation as the Tasker export.
        String pair = String.format(Locale.US, "%.5f,%.5f", lat, lon);
        int comma = pair.indexOf(',');
        double roundedLat = Double.parseDouble(pair.substring(0, comma));
        double roundedLon = Double.parseDouble(pair.substring(comma + 1));

        // Older route address strings sometimes carry a coordinate suffix. Refresh
        // that suffix from the actual delivery marker, but never add one to a
        // plain ticket address or alter other notes/identity text.
        Matcher suffix = TRAILING_PAIR.matcher(address);
        if (suffix.find() && valid(Double.parseDouble(suffix.group(1)), Double.parseDouble(suffix.group(2)))) {
            address = address.substring(0, suffix.start(1)) + pair;
        }
        return new Stop(address, roundedLat, roundedLon);
    }

    private OfficeExportCoordinates() {}
}
