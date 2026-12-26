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
        int best = -1;
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            File tf = new File(z, "temp");
            if (!tf.canRead()) continue;
            try (BufferedReader br = new BufferedReader(new FileReader(tf))) {
                String line = br.readLine();
                if (line == null) continue;
                int raw = Integer.parseInt(line.trim());
                int c = raw > 1000 ? raw / 1000 : raw;
                if (c >= 10 && c <= 130 && c > best) best = c;
            } catch (Exception ignored) {
            }
        }
        return best;
    }
}
