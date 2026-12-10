package org.goten.app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipInputStream;

final class PlaceSearch {
    static final class Result {
        final String name;
        final Coordinates point;

        Result(String name, Coordinates point) {
            this.name = name;
            this.point = point;
        }
    }

    static List<Result> find(InputStream archive, String query) throws IOException {
        String[] terms = query.trim().toLowerCase(Locale.ROOT).split("[,\\s]+");
        List<Result> matches = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(archive)) {
            if (zip.getNextEntry() == null) throw new IOException("Place index is empty");
            BufferedReader lines = new BufferedReader(new InputStreamReader(zip, StandardCharsets.UTF_8));
            lines.readLine();
            for (String line; matches.size() < 40 && (line = lines.readLine()) != null;) {
                String[] fields = line.split("\\|", -1);
                if (fields.length < 13) continue;
                String name = fields[4] + ", " + fields[0];
                String searchable = name.toLowerCase(Locale.ROOT);
                boolean found = true;
                for (String term : terms) {
                    if (!searchable.contains(term)) { found = false; break; }
                }
                if (!found) continue;
                try {
                    matches.add(new Result(name, new Coordinates(Double.parseDouble(fields[11]), Double.parseDouble(fields[12]))));
                } catch (IllegalArgumentException invalid) {
                    // Skip records without a usable point.
                }
            }
        }
        return matches;
    }
}
