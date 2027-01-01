package org.openfyt.companion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java GitHub Releases checker and Stm32ud.bin downloader for NicolasKheirallah/OpenFYT-MCU.
 * Uses only java.net and a minimal JSON parser so it runs in both Android and pure-JVM tests.
 */
public final class GitHubReleaseChecker {
    public static final String REPO = "NicolasKheirallah/OpenFYT-MCU";
    public static final String RELEASES_API = "https://api.github.com/repos/" + REPO + "/releases?per_page=10";
    public static final String RELEASES_WEB = "https://github.com/" + REPO + "/releases";
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_REDIRECTS = 5;

    private static final List<String> ALLOWED_HOSTS = Arrays.asList(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
    );

    public static final class Asset {
        public final String name;
        public final String downloadUrl;
        public final long size;

        public Asset(String name, String downloadUrl, long size) {
            this.name = name;
            this.downloadUrl = downloadUrl;
            this.size = size;
        }
    }

    public static final class Release {
        public final String tagName;
        public final String name;
        public final String htmlUrl;
        public final String publishedAt;
        public final boolean prerelease;
        public final List<Asset> assets;

        public Release(String tagName, String name, String htmlUrl, String publishedAt,
                       boolean prerelease, List<Asset> assets) {
            this.tagName = tagName;
            this.name = name;
            this.htmlUrl = htmlUrl;
            this.publishedAt = publishedAt;
            this.prerelease = prerelease;
            this.assets = Collections.unmodifiableList(assets);
        }

        /**
         * The update file for the installed branch and camera tag: Stm32ud[_BRANCH][_E60].bin, where a
         * name without a branch means NOR. Null if the release has none, if the installed version is unknown
         * or if the unit is not an L7870: these file names are for that platform only.
         */
        public Asset findStm32Asset(String currentMcuVersion) {
            String branch = UpdateValidator.branchOf(currentMcuVersion == null ? "" : currentMcuVersion);
            if (branch == null || !"L7870".equals(UpdateValidator.platformOf(currentMcuVersion))) return null;
            String wanted = "stm32ud" + (branch.equalsIgnoreCase("NOR") ? "" : "_" + branch)
                    + (currentMcuVersion.toUpperCase(Locale.US).contains("E60") ? "_e60" : "") + ".bin";
            return named(wanted);
        }

        /** The signature published for a file, or null. */
        public Asset findSignature(Asset of) {
            return named(of.name + ".sig");
        }

        private Asset named(String name) {
            for (Asset a : assets) if (a.name.equalsIgnoreCase(name)) return a;
            return null;
        }

        private boolean hasFirmware() {
            for (Asset a : assets) if (a.name.toLowerCase(Locale.US).matches("stm32ud.*\\.bin")) return true;
            return false;
        }

        public Asset findApkAsset() {
            for (Asset a : assets) {
                if (a.name.toLowerCase(Locale.US).endsWith(".apk")) return a;
            }
            return null;
        }

        public String shortDate() {
            if (publishedAt == null || publishedAt.length() < 10) return "";
            return publishedAt.substring(0, 10);
        }
    }

    public static final class CheckResult {
        public final Release latestAny;
        public final Release latestFirmware;
        public final Release latestCompanion;
        public final Asset firmwareAsset;
        public final boolean companionUpdateAvailable;

        public CheckResult(Release latestAny, Release latestFirmware, Release latestCompanion,
                           Asset firmwareAsset, boolean companionUpdateAvailable) {
            this.latestAny = latestAny;
            this.latestFirmware = latestFirmware;
            this.latestCompanion = latestCompanion;
            this.firmwareAsset = firmwareAsset;
            this.companionUpdateAvailable = companionUpdateAvailable;
        }
    }

    private GitHubReleaseChecker() {}

    public static CheckResult checkLatest(String currentAppVersion, String currentMcuVersion) throws IOException {
        byte[] raw = httpGetBytes(RELEASES_API, "application/vnd.github+json", MAX_JSON_BYTES);
        String json = new String(raw, StandardCharsets.UTF_8);
        return evaluateReleases(parseReleasesJson(json), currentAppVersion, currentMcuVersion);
    }

    public static byte[] downloadFirmware(Asset asset) throws IOException {
        if (asset == null || asset.downloadUrl == null || asset.downloadUrl.isEmpty()) {
            throw new IOException("No firmware download URL");
        }
        return httpGetBytes(asset.downloadUrl, "application/octet-stream", UpdateValidator.LIMIT + 1);
    }

    /** The published signature, or null if there is none. */
    public static byte[] downloadSignature(Asset signature) throws IOException {
        return signature == null ? null : httpGetBytes(signature.downloadUrl, "application/octet-stream", 1024);
    }

    public static CheckResult evaluateReleases(List<Release> releases,
                                               String currentAppVersion,
                                               String currentMcuVersion) {
        Release latestAny = null;
        Release latestFirmware = null;
        Release latestCompanion = null;
        Asset firmwareAsset = null;

        for (Release r : releases) {
            if (r == null || r.prerelease) continue;
            if (latestAny == null) latestAny = r;
            if (latestFirmware == null && r.hasFirmware()) {
                latestFirmware = r;
                firmwareAsset = r.findStm32Asset(currentMcuVersion);   // Null: nothing for this unit.
            }
            if (latestCompanion == null) {
                if (r.findApkAsset() != null || r.tagName.toLowerCase(Locale.US).startsWith("companion-")) {
                    latestCompanion = r;
                }
            }
        }
        boolean appNewer = latestCompanion != null
                && isNewerVersion(latestCompanion.tagName, currentAppVersion);
        return new CheckResult(latestAny, latestFirmware, latestCompanion, firmwareAsset, appNewer);
    }

    /** Returns true if candidateTag has a strictly higher numeric version than currentVersion. */
    public static boolean isNewerVersion(String candidateTag, String currentVersion) {
        int[] cand = parseVersionParts(candidateTag);
        int[] curr = parseVersionParts(currentVersion);
        if (cand == null || curr == null) return false;
        int n = Math.max(cand.length, curr.length);
        for (int i = 0; i < n; i++) {
            int a = i < cand.length ? cand[i] : 0;
            int b = i < curr.length ? curr[i] : 0;
            if (a != b) return a > b;
        }
        return false;
    }

    static int[] parseVersionParts(String s) {
        if (s == null) return null;
        int start = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                start = i;
                break;
            }
        }
        if (start < 0) return null;
        List<Integer> parts = new ArrayList<>();
        long cur = 0;
        boolean inNum = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                cur = Math.min(Integer.MAX_VALUE, cur * 10 + (c - '0'));
                inNum = true;
            } else if (c == '.' && inNum) {
                parts.add((int) cur);
                cur = 0;
                inNum = false;
            } else {
                break;
            }
        }
        if (inNum) parts.add((int) cur);
        if (parts.isEmpty()) return null;
        int[] out = new int[parts.size()];
        for (int i = 0; i < parts.size(); i++) out[i] = parts.get(i);
        return out;
    }

    public static boolean isAllowedUrl(String urlStr) {
        if (urlStr == null) return false;
        try {
            URI uri = URI.create(urlStr);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            return ALLOWED_HOSTS.contains(host.toLowerCase(Locale.US));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] httpGetBytes(String startUrl, String accept, int maxBytes) throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!isAllowedUrl(current)) {
                throw new IOException("Blocked untrusted URL: " + current);
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", accept);
            conn.setRequestProperty("User-Agent", "OpenFYT-Companion");
            try {
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) throw new IOException("Redirect without Location");
                    current = URI.create(current).resolve(loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("GitHub HTTP " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > maxBytes) {
                            throw new IOException("Response exceeds size limit (" + maxBytes + " bytes)");
                        }
                    }
                    return out.toByteArray();
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    @SuppressWarnings("unchecked")
    public static List<Release> parseReleasesJson(String json) throws IOException {
        if (json == null || json.length() > MAX_JSON_BYTES) {
            throw new IOException("Release JSON exceeds size limit (" + MAX_JSON_BYTES + " characters)");
        }
        Object parsed;
        try {
            parsed = MiniJson.parse(json, 64);
        } catch (MiniJson.ParseException e) {
            throw new IOException("Invalid release JSON: " + e.getMessage(), e);
        }
        if (!(parsed instanceof List<?>)) {
            throw new IOException("Expected JSON array from GitHub releases API");
        }
        List<Release> out = new ArrayList<>();
        for (Object item : (List<?>) parsed) {
            if (!(item instanceof Map<?, ?>)) continue;
            Map<String, Object> m = (Map<String, Object>) item;
            if (Boolean.TRUE.equals(m.get("draft"))) continue;
            String tag = asString(m.get("tag_name"));
            if (tag.isEmpty()) continue;
            String name = asString(m.get("name"));
            if (name.isEmpty()) name = tag;
            String htmlUrl = asString(m.get("html_url"));
            String publishedAt = asString(m.get("published_at"));
            boolean prerelease = Boolean.TRUE.equals(m.get("prerelease"));
            List<Asset> assets = new ArrayList<>();
            Object rawAssets = m.get("assets");
            if (rawAssets instanceof List<?>) {
                for (Object ao : (List<?>) rawAssets) {
                    if (!(ao instanceof Map<?, ?>)) continue;
                    Map<String, Object> am = (Map<String, Object>) ao;
                    String aname = asString(am.get("name"));
                    String aurl = asString(am.get("browser_download_url"));
                    long asize = asLong(am.get("size"));
                    if (!aname.isEmpty() && !aurl.isEmpty()) {
                        assets.add(new Asset(aname, aurl, asize));
                    }
                }
            }
            out.add(new Release(tag, name, htmlUrl, publishedAt, prerelease, assets));
        }
        return out;
    }

    private static String asString(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static long asLong(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0L;
    }

}
