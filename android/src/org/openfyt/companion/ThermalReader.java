package org.openfyt.companion;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;

/** Reads Android SoC thermal zone temperature in degrees Celsius (or -1 if unavailable). */
public final class ThermalReader {
    private ThermalReader() {}
    private static volatile File[] cachedZones;

    public static int readSocTempC() {
        File[] zones = cachedZones;
        if (zones == null) {
            File[] listed = new File("/sys/class/thermal").listFiles();
            if (listed == null) return -1;
            List<File> found = new ArrayList<>();
            for (File z : listed)
                if (z.getName().startsWith("thermal_zone")) found.add(z);
            zones = found.toArray(new File[0]);
            cachedZones = zones;
        }
        int best = -1, other = -1;
        for (File z : zones) {
            // Read type first so irrelevant zones never open their temp node.
            String type = type(z);
            boolean soc = type.matches(".*(cpu|soc|gpu|tsens|apss|cluster).*");
            if (!soc && type.matches(".*(batt|bms|pmic|modem|charg|usb|skin).*")) continue;
            File tf = new File(z, "temp");
            if (!tf.canRead()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(tf))) {
                String line = br.readLine();
                if (line == null) continue;
                int raw = Integer.parseInt(line.trim());
                int c = raw > 1000 ? raw / 1000 : raw;
                if (c < 10 || c > 130) continue;
                if (soc) best = Math.max(best, c);
                else other = Math.max(other, c);
            } catch (Exception ignored) {
            }
        }
        return best >= 0 ? best : other;
    }

    private static String type(File zone) {
        try (BufferedReader br = new BufferedReader(new FileReader(new File(zone, "type")))) {
            String line = br.readLine();
            return line == null ? "" : line.trim().toLowerCase(java.util.Locale.US);
        } catch (java.io.IOException e) {
            return "";
        }
    }
}
