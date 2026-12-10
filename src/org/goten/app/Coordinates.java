package org.goten.app;

import java.util.Locale;

/** Coordinates for offline pins, clipboard text and Google Maps links. */
final class Coordinates {
    final double latitude;
    final double longitude;

    Coordinates(double latitude, double longitude) {
        if (Double.isNaN(latitude) || Double.isNaN(longitude)
                || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("Invalid GPS coordinates");
        }
        this.latitude = latitude;
        this.longitude = longitude;
    }

    String text() {
        return String.format(Locale.ROOT, "%.6f, %.6f", latitude, longitude);
    }

    String googleMapsGeoUri() {
        String point = text().replace(", ", ",");
        return "geo:" + point + "?q=" + point;
    }

    String googleMapsUrl() {
        return "https://www.google.com/maps/search/?api=1&query=" + text().replace(", ", "%2C");
    }
}
