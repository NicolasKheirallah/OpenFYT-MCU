package org.openfyt.companion;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/** Reads Android SoC thermal zone temperature in degrees Celsius (or -1 if unavailable). */
public final class ThermalReader {
    private ThermalReader() {}

    public static int readSocTempC() {
        File dir = new File("/sys/class/thermal");
        File[] zones = dir.listFiles();
        if (zones == null) return -1;
        int best = -1, other = -1;
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            File tf = new File(z, "temp");
            if (!tf.canRead()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(tf))) {
                String line = br.readLine();
                if (line == null) continue;
                int raw = Integer.parseInt(line.trim());
                int c = raw > 1000 ? raw / 1000 : raw;
                if (c < 10 || c > 130) continue;
                String type = type(z);
                if (type.matches(".*(cpu|soc|gpu|tsens|apss|cluster).*")) best = Math.max(best, c);
                else if (!type.matches(".*(batt|bms|pmic|modem|charg|usb|skin).*")) other = Math.max(other, c);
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
