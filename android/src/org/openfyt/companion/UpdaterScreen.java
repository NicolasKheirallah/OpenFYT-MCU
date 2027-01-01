package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.Locale;

/**
 * Material 3 Route B MCU Updater screen.
 * Features live vehicle preconditions (ACC/power & FYT service), clean hairline-divided
 * M3 pre-flight verification rows, quiet SHA-256 digest footer, explicit warning
 * acknowledgment gate for variant tags (e.g. _3G_), and locked FLASH MCU confirmation.
 */
public final class UpdaterScreen {
    public interface Actions {
        void onPickFile();
        void onCheckGitHubReleases();
        void onDownloadGitHubFirmware(GitHubReleaseChecker.Asset asset, GitHubReleaseChecker.Asset signature);
        void onOpenUrl(String url);
        String onExecuteRouteBFlash(File validatedFile);
        void onNotify(String message);
    }

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;

    private final EditText pathInput;
    private final M3Components.StatusChip overallChip;
    private final M3Components.StatusChip releaseChip;
    private final TextView releaseSummary;
    private final LinearLayout checkReleasesBtn, downloadReleaseBtn, openReleaseBtn;
    private final CheckRow chkVehicle, chkChecksum, chkHeader, chkPlatform, chkCrc;
    private final TextView digestFooter;
    private final LinearLayout warningBox;
    private final TextView warningText;
    private final CheckBox warningAck;
    private final LinearLayout flashBtn;
    private final TextView resultBanner;

    private File validatedFile;
    private String validatedHash = "";
    private boolean validatedPlatform;
    private int validatedAppSize;
    private long receivedAt;
    private final Runnable expire = () -> updateDiag(null);
    private final java.util.List<String> imageWarnings = new java.util.ArrayList<>();
    private final java.util.List<String> fileWarnings = new java.util.ArrayList<>();
    private String candidateVersion;
    private String lastWarningKey = "";
    private GitHubReleaseChecker.Asset latestFirmwareAsset, latestSignature;
    private File stagedFile;
    private long validatedId = -1;
    private String latestReleaseUrl = GitHubReleaseChecker.RELEASES_WEB;

    public void close() { root.removeCallbacks(expire); }

    private String mcuVersion, preFlashVersion;
    private boolean dispatched;
    public void setMcuVersion(String version) {
        mcuVersion = version;
        recomputeWarnings();
        if (dispatched && validatedId < 0) {
            String outcome = UpdaterRules.postFlashOutcome(candidateVersion, preFlashVersion, version);
            resultBanner.setVisibility(View.VISIBLE);
            if (UpdaterRules.POST_VERIFIED.equals(outcome)) {
                resultBanner.setTextColor(M3Tokens.WARNING);
                resultBanner.setText("MCU version matches " + version + ". Vendor completion is unconfirmed.");
            } else if (UpdaterRules.POST_UNCHANGED.equals(outcome)) {
                resultBanner.setTextColor(M3Tokens.WARNING);
                resultBanner.setText("Update not verified: MCU still reports " + version);
            } else if (UpdaterRules.POST_CHANGED.equals(outcome)) {
                resultBanner.setTextColor(M3Tokens.WARNING);
                resultBanner.setText("Unverified post-flash: MCU reports " + version
                        + ", expected " + (candidateVersion == null ? "unknown" : candidateVersion));
            } else {
                resultBanner.setTextColor(M3Tokens.WARNING);
                resultBanner.setText("Unverified post-flash: MCU version unavailable (expected "
                        + (candidateVersion == null ? "unknown" : candidateVersion) + ")");
            }
        }
    }
    /** The image ID from F4 05. The unit restarts during an update, so the expected ID is stored. */
    public void setImageId(long running) {
        long expected = prefs().getLong("expectedImage", -1);
        if (expected < 0) return;
        boolean same = running == expected;
        if (same) prefs().edit().remove("expectedImage").apply();
        resultBanner.setVisibility(View.VISIBLE);
        resultBanner.setTextColor(same ? M3Tokens.SUCCESS : M3Tokens.WARNING);
        resultBanner.setText(String.format(Locale.US, same ? "Verified: the MCU runs the update image (ID %08X)"
                : "The MCU does not run the last update image. Running ID %08X, expected %08X.", running, expected));
    }

    private android.content.SharedPreferences prefs() {
        return ctx.getSharedPreferences("updater", Context.MODE_PRIVATE);
    }

    /** One update per app run: com.syu.ms reports no result, so a second tap must not follow. */
    public void lockAfterDispatch() {
        if (validatedId >= 0) prefs().edit().putLong("expectedImage", validatedId).apply();
        else prefs().edit().remove("expectedImage").apply();       // A stock image has no ID.
        preFlashVersion = mcuVersion;
        dispatched = true;
        updateFlashButtonState();
    }

    private boolean fresh() {
        return lastDiag != null && android.os.SystemClock.elapsedRealtime() - receivedAt < 5000;
    }

    private boolean vehicleReady() {
        return UpdaterRules.ready(fytReady, lastDiag,
                android.os.SystemClock.elapsedRealtime() - receivedAt);
    }

    private boolean needsAck() {
        return !imageWarnings.isEmpty() || !fresh();
    }

    private boolean migrationBlocked() {
        return UpdaterRules.legacyMigrationBlocked(mcuVersion, validatedAppSize);
    }

    public boolean stillReady(File file) {
        if (dispatched || file == null || validatedFile == null || !file.equals(validatedFile)
                || !file.getPath().equals(pathInput.getText().toString().trim())
                || !validatedPlatform || migrationBlocked() || !vehicleReady()
                || (needsAck() && !warningAck.isChecked())) return false;
        UpdateValidator.Result now = UpdateValidator.validateFile(file);
        if (!now.valid || !now.hasL7870 || validatedHash == null || validatedHash.isEmpty()
                || !validatedHash.equals(now.sha256)) return false;
        if (!ReleaseKey.RSA.isEmpty()) {
            File sig = signatureFor(file);
            return sig != null && sig.isFile() && UpdateValidator.signed(file, sig, ReleaseKey.RSA);
        }
        return ReleaseKey.ALLOW_UNSIGNED_FLASH;
    }

    /** Persists the updater's validated/locked state across Activity recreation. */
    public void saveState(Bundle out) {
        if (out == null) return;
        out.putString("updater.path", pathInput.getText().toString());
        out.putString("updater.hash", validatedHash == null ? "" : validatedHash);
        out.putString("updater.candidateVersion", candidateVersion);
        out.putString("updater.stagedPath", stagedFile == null ? null : stagedFile.getAbsolutePath());
        out.putBoolean("updater.dispatched", dispatched);
        out.putString("updater.preFlashVersion", preFlashVersion);
        out.putString("updater.mcuVersion", mcuVersion);
    }

    /** Restores display/lock state, re-validating any previously validated image against disk. */
    public void restoreState(Bundle in) {
        if (in == null) return;
        mcuVersion = in.getString("updater.mcuVersion");
        preFlashVersion = in.getString("updater.preFlashVersion");
        String savedCandidate = in.getString("updater.candidateVersion");
        dispatched = in.getBoolean("updater.dispatched", false);
        String stagedPath = in.getString("updater.stagedPath");
        if (stagedPath != null && !stagedPath.isEmpty()) stagedFile = new File(stagedPath);
        String path = in.getString("updater.path");
        String hash = in.getString("updater.hash");
        if (path != null && !path.isEmpty()) {
            pathInput.setText(path);
            if (hash != null && !hash.isEmpty()) validateCurrentPath(false);
        }
        if (candidateVersion == null) candidateVersion = savedCandidate;
        recomputeWarnings();
        if (dispatched && mcuVersion != null) setMcuVersion(mcuVersion);
    }

    public void showResult(String status) {
        resultBanner.setVisibility(View.VISIBLE);
        resultBanner.setTextColor(status.startsWith("QUEUED:") ? M3Tokens.PRIMARY : M3Tokens.WARNING);
        resultBanner.setText(status);
    }
    private boolean hasWarnings = false;
    private boolean fytReady = false;
    private OpenFytProtocol.DiagSnapshot lastDiag;

    private static final class CheckRow {
        final LinearLayout root;
        final M3Components.StatusChip badge;
        final TextView detail;

        CheckRow(Context ctx, String title, String initialDetail) {
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            int py = M3Tokens.dp(ctx, 10);
            root.setPadding(M3Tokens.dp(ctx, 4), py, M3Tokens.dp(ctx, 4), py);

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.rightMargin = M3Tokens.dp(ctx, 10);
            texts.setLayoutParams(tlp);
            texts.addView(M3Components.text(ctx, title, M3Tokens.TYPE_BODY_LG, M3Tokens.ON_SURFACE, true));
            detail = M3Components.tabularText(ctx, initialDetail, M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_SURFACE_VARIANT, false);
            texts.addView(detail);
            root.addView(texts);

            badge = new M3Components.StatusChip(ctx, 0, "Pending", M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
            root.addView(badge.root);
        }

        void setState(Context ctx, int state, String text, String desc) {
            detail.setText(desc);
            if (state == 1) {
                badge.update(ctx, R.drawable.ic_check_circle, text, M3Tokens.SUCCESS_CONTAINER, M3Tokens.ON_SUCCESS_CONTAINER);
            } else if (state == 2) {
                badge.update(ctx, R.drawable.ic_warning, text, M3Tokens.WARNING_CONTAINER, M3Tokens.ON_WARNING_CONTAINER);
            } else if (state == 3) {
                badge.update(ctx, R.drawable.ic_warning, text, M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
            } else {
                badge.update(ctx, 0, text, M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
            }
        }
    }

    public UpdaterScreen(Context ctx, Actions actions) {
        this.ctx = ctx;
        this.actions = actions;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout cols = new LinearLayout(ctx);
        cols.setOrientation(LinearLayout.HORIZONTAL);

        // --- Left Column (45%): GitHub Releases, Step 1 Image Selection & Safety Notice ---
        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(M3Components.weightParams(0.45f, 0));

        LinearLayout releaseCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        LinearLayout relHead = new LinearLayout(ctx);
        relHead.setOrientation(LinearLayout.HORIZONTAL);
        relHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView relTitle = M3Components.text(ctx, "GitHub Releases", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true);
        relTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        relHead.addView(relTitle);
        releaseChip = new M3Components.StatusChip(ctx, R.drawable.ic_refresh, "Not Checked",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        relHead.addView(releaseChip.root);
        releaseCard.addView(relHead);
        M3Components.addGap(ctx, releaseCard, 6);
        releaseSummary = M3Components.text(ctx,
                "Check " + GitHubReleaseChecker.REPO + " for new MCU firmware (Stm32ud.bin) or companion releases.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false);
        releaseCard.addView(releaseSummary);
        M3Components.addGap(ctx, releaseCard, 10);

        LinearLayout relBtnRow = new LinearLayout(ctx);
        relBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        checkReleasesBtn = M3Components.tonalButton(ctx, "Check GitHub", R.drawable.ic_refresh, v -> actions.onCheckGitHubReleases());
        relBtnRow.addView(checkReleasesBtn);
        M3Components.addGap(ctx, relBtnRow, 8);
        downloadReleaseBtn = M3Components.filledButton(ctx, "Download Stm32ud.bin", R.drawable.ic_nav_update, v -> {
            if (latestFirmwareAsset != null) actions.onDownloadGitHubFirmware(latestFirmwareAsset, latestSignature);
        });
        downloadReleaseBtn.setVisibility(View.GONE);
        relBtnRow.addView(downloadReleaseBtn);
        M3Components.addGap(ctx, relBtnRow, 8);
        openReleaseBtn = M3Components.tonalButton(ctx, "Open Release", R.drawable.ic_folder, v -> actions.onOpenUrl(latestReleaseUrl));
        openReleaseBtn.setVisibility(View.GONE);
        relBtnRow.addView(openReleaseBtn);
        releaseCard.addView(relBtnRow);
        left.addView(releaseCard);

        M3Components.addGap(ctx, left, 12);

        LinearLayout selectCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        selectCard.addView(M3Components.text(ctx, "1. Select Firmware Image", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, selectCard, 6);
        selectCard.addView(M3Components.text(ctx,
                "Pick a Stm32ud.bin update package from storage or enter a local path to run pre-flight verification.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, selectCard, 12);

        pathInput = new EditText(ctx);
        pathInput.setHint("Choose a file, or type a path Android can read");
        pathInput.setTextColor(M3Tokens.ON_SURFACE);
        pathInput.setHintTextColor(M3Tokens.ON_SURFACE_VARIANT);
        pathInput.setTextSize(M3Tokens.TYPE_BODY_MD);
        pathInput.setSingleLine(true);
        pathInput.setBackground(M3Components.roundedShape(ctx, M3Tokens.SURFACE_CONTAINER_LOWEST, M3Tokens.R_MD, M3Tokens.OUTLINE_VARIANT, 1));
        int px = M3Tokens.dp(ctx, 12);
        int py = M3Tokens.dp(ctx, 10);
        pathInput.setPadding(px, py, px, py);
        selectCard.addView(pathInput);
        M3Components.addGap(ctx, selectCard, 12);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.addView(M3Components.tonalButton(ctx, "Choose File", R.drawable.ic_folder, v -> actions.onPickFile()));
        M3Components.addGap(ctx, btnRow, 8);
        btnRow.addView(M3Components.filledButton(ctx, "Verify Image", R.drawable.ic_check_circle, v -> validateCurrentPath()));
        selectCard.addView(btnRow);
        left.addView(selectCard);

        M3Components.addGap(ctx, left, 12);

        // High-contrast daylight-readable Safety Card
        LinearLayout safetyCard = M3Components.tonalCard(ctx, M3Tokens.WARNING_CONTAINER, M3Tokens.R_LG, 16);
        safetyCard.setBackground(M3Components.roundedShape(ctx, M3Tokens.WARNING_CONTAINER, M3Tokens.R_LG, M3Tokens.WARNING, 1));
        LinearLayout sHead = new LinearLayout(ctx);
        sHead.setOrientation(LinearLayout.HORIZONTAL);
        sHead.setGravity(Gravity.CENTER_VERTICAL);
        sHead.addView(M3Components.iconView(ctx, R.drawable.ic_warning, 18, M3Tokens.ON_WARNING_CONTAINER));
        M3Components.addGap(ctx, sHead, 8);
        sHead.addView(M3Components.text(ctx, "Before You Update", M3Tokens.TYPE_TITLE_SM, M3Tokens.ON_WARNING_CONTAINER, true));
        safetyCard.addView(sHead);
        M3Components.addGap(ctx, safetyCard, 8);
        safetyCard.addView(M3Components.text(ctx,
                "• Flashing is at your own risk and can leave the unit unusable.\n"
                + "• Use only on listed hardware. Keep a stock recovery USB stick for this exact unit.\n"
                + "• Park the vehicle and keep ignition ACC ON with stable battery voltage.\n"
                + "• If a write is interrupted or fails, reboot Android before retrying.\n"
                + "• If the handbrake wire is not connected or its reporting is off, Android may allow video while driving.\n"
                + "• OpenFYT is not certified and not affiliated with FYT.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_WARNING_CONTAINER, false));
        left.addView(safetyCard);

        cols.addView(left);

        // --- Right Column (55%): Step 2 Pre-Flight Checklist + Step 3 Flash Trigger ---
        LinearLayout right = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        right.setLayoutParams(M3Components.weightParams(0.55f, M3Tokens.dp(ctx, 14)));

        LinearLayout rHead = new LinearLayout(ctx);
        rHead.setOrientation(LinearLayout.HORIZONTAL);
        rHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView rt = M3Components.text(ctx, "2. Pre-Flight Verification", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true);
        rt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rHead.addView(rt);
        overallChip = new M3Components.StatusChip(ctx, R.drawable.ic_lock, "Not Verified",
                M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        rHead.addView(overallChip.root);
        right.addView(rHead);

        M3Components.addGap(ctx, right, 8);
        right.addView(M3Components.hairlineDivider(ctx));

        chkVehicle = new CheckRow(ctx, "Vehicle & Service Readiness", "Checking FYT service and ACC power state");
        chkChecksum = new CheckRow(ctx, "Checksum & 50 KiB Size Limit", "Awaiting firmware file");
        chkHeader = new CheckRow(ctx, "N32G031 Header & Cortex-M0 Vectors", "Family signature and Thumb reset vector");
        chkPlatform = new CheckRow(ctx, "Platform Policy (L7870 Route B)", "Parses the `_53_L…_` tag, then applies the Companion Route B policy");
        chkCrc = new CheckRow(ctx, "OpenFYT Integrity (OFCK CRC-32)", "Verifies embedded image checksum");

        CheckRow[] rows = new CheckRow[]{chkVehicle, chkChecksum, chkHeader, chkPlatform, chkCrc};
        for (int i = 0; i < rows.length; i++) {
            right.addView(rows[i].root);
            if (i < rows.length - 1) right.addView(M3Components.hairlineDivider(ctx));
        }

        M3Components.addGap(ctx, right, 8);
        digestFooter = M3Components.tabularText(ctx, "SHA-256: —", M3Tokens.TYPE_LABEL_SM, M3Tokens.ON_SURFACE_VARIANT, false);
        right.addView(digestFooter);

        M3Components.addGap(ctx, right, 10);

        // Explicit Warning Acknowledgment Gate (full 56dp tappable row for AAOS touch)
        warningBox = M3Components.tonalCard(ctx, M3Tokens.WARNING_CONTAINER, M3Tokens.R_MD, 12);
        warningBox.setBackground(M3Components.roundedShape(ctx, M3Tokens.WARNING_CONTAINER, M3Tokens.R_MD, M3Tokens.WARNING, 1));
        warningText = M3Components.text(ctx, "", M3Tokens.TYPE_LABEL_MD, M3Tokens.ON_WARNING_CONTAINER, true);
        warningBox.addView(warningText);
        warningAck = new CheckBox(ctx);
        warningAck.setMinimumHeight(M3Tokens.dp(ctx, 48));
        warningAck.setText("I have read these notices and this image is meant for my head unit");
        warningAck.setTextColor(M3Tokens.ON_WARNING_CONTAINER);
        warningAck.setTextSize(M3Tokens.TYPE_BODY_MD);
        warningAck.setOnCheckedChangeListener((b, c) -> updateFlashButtonState());
        warningBox.addView(warningAck);
        warningBox.setVisibility(View.GONE);
        right.addView(warningBox);

        M3Components.addGap(ctx, right, 12);

        flashBtn = M3Components.dangerButton(ctx, "Start MCU Update (Locked)", R.drawable.ic_lock, v -> confirmFlash());
        M3Components.setPillButtonEnabled(flashBtn, false);
        right.addView(flashBtn);

        resultBanner = M3Components.monoBlock(ctx, "");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = M3Tokens.dp(ctx, 10);
        resultBanner.setLayoutParams(rlp);
        if (prefs().getLong("expectedImage", -1) >= 0) {
            showResult("Update unverified. Read the running MCU image ID before retrying.");
        } else resultBanner.setVisibility(View.GONE);
        right.addView(resultBanner);

        cols.addView(right);
        root.addView(cols);
        refreshVehicleCheck();
        updateWarningBox();
        updateFlashButtonState();
    }

    public void setReleaseChecking(boolean checking) {
        M3Components.setPillButtonEnabled(checkReleasesBtn, !checking);
        M3Components.setPillButtonLabel(checkReleasesBtn, checking ? "Checking…" : "Check GitHub");
        if (checking) {
            releaseChip.update(ctx, R.drawable.ic_refresh, "Checking",
                    M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
            releaseSummary.setText("Contacting GitHub Releases for " + GitHubReleaseChecker.REPO + "…");
        }
    }

    public void setDownloadingFirmware(boolean downloading) {
        M3Components.setPillButtonEnabled(downloadReleaseBtn, !downloading);
        M3Components.setPillButtonLabel(downloadReleaseBtn, downloading ? "Downloading…" : "Download Stm32ud.bin");
    }

    public void setReleaseResult(GitHubReleaseChecker.CheckResult res, String currentAppVersion) {
        setReleaseChecking(false);
        latestFirmwareAsset = res.firmwareAsset;
        latestSignature = res.firmwareAsset != null ? res.latestFirmware.findSignature(res.firmwareAsset) : null;
        GitHubReleaseChecker.Release display = res.latestFirmware != null ? res.latestFirmware : res.latestAny;
        latestReleaseUrl = display != null && !display.htmlUrl.isEmpty()
                ? display.htmlUrl : GitHubReleaseChecker.RELEASES_WEB;
        openReleaseBtn.setVisibility(View.VISIBLE);

        if (res.latestAny == null) {
            releaseChip.update(ctx, R.drawable.ic_warning, "None Found",
                    M3Tokens.WARNING_CONTAINER, M3Tokens.ON_WARNING_CONTAINER);
            releaseSummary.setText("No published releases found on GitHub yet.");
            downloadReleaseBtn.setVisibility(View.GONE);
            return;
        }

        StringBuilder sb = new StringBuilder();
        if (res.latestFirmware != null && res.firmwareAsset != null) {
            sb.append("MCU firmware: ").append(res.latestFirmware.tagName);
            if (!res.latestFirmware.shortDate().isEmpty()) sb.append(" (").append(res.latestFirmware.shortDate()).append(")");
            sb.append(" · ").append(res.firmwareAsset.name).append(" (").append(res.firmwareAsset.size).append(" B)");
            downloadReleaseBtn.setVisibility(View.VISIBLE);
            M3Components.setPillButtonEnabled(downloadReleaseBtn, true);
        } else {
            sb.append("Latest release: ").append(res.latestAny.tagName);
            if (!res.latestAny.shortDate().isEmpty()) sb.append(" (").append(res.latestAny.shortDate()).append(")");
            sb.append(res.latestFirmware == null ? " · No update file attached."
                    : mcuVersion == null || mcuVersion.isEmpty() ? " · Installed MCU version unknown, so no update file is offered."
                    : " · No update file for this unit's variant.");
            downloadReleaseBtn.setVisibility(View.GONE);
        }
        if (res.latestCompanion != null) {
            sb.append("\nCompanion: ").append(res.latestCompanion.tagName)
                    .append(res.companionUpdateAvailable ? " (newer than v" + currentAppVersion + ")" : " (up to date)");
        }
        if (mcuVersion != null && !mcuVersion.isEmpty()) {
            sb.append("\nInstalled MCU: ").append(mcuVersion);
        }
        releaseSummary.setText(sb.toString());

        if (res.firmwareAsset != null || res.companionUpdateAvailable) {
            releaseChip.update(ctx, R.drawable.ic_check_circle,
                    res.firmwareAsset != null ? "Firmware Found" : "App Update",
                    M3Tokens.SUCCESS_CONTAINER, M3Tokens.ON_SUCCESS_CONTAINER);
        } else {
            releaseChip.update(ctx, R.drawable.ic_check_circle, "Up to Date",
                    M3Tokens.SURFACE_CONTAINER_HIGH, M3Tokens.ON_SURFACE_VARIANT);
        }
    }

    public void setReleaseError(String error) {
        setReleaseChecking(false);
        releaseChip.update(ctx, R.drawable.ic_warning, "Check Failed",
                M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
        releaseSummary.setText("Could not check GitHub Releases: " + error);
    }

    public void updateFytReady(boolean ready) {
        this.fytReady = ready;
        refreshVehicleCheck();
        updateWarningBox();
        updateFlashButtonState();
    }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        root.removeCallbacks(expire);
        this.lastDiag = d;
        receivedAt = android.os.SystemClock.elapsedRealtime();
        if (d != null) root.postDelayed(expire, 5000);
        refreshVehicleCheck();
        updateWarningBox();
        updateFlashButtonState();
    }

    private String serialStatus = "Checking MCU UART…";
    private boolean linkOpen;

    public void updateSerialStatus(String status, boolean connected) {
        serialStatus = status;
        linkOpen = connected;
        refreshVehicleCheck();
    }

    private void refreshVehicleCheck() {
        if (!fytReady) {
            chkVehicle.setState(ctx, 3, "Offline", "FYT system service unavailable — Route B requires com.syu.ms");
            return;
        }
        if (fresh()) {
            boolean accOk = lastDiag.acc();
            boolean voltOk = lastDiag.supply >= OpenFytProtocol.FLASH_SUPPLY_MIN;
            boolean ok = accOk && voltOk;
            chkVehicle.setState(ctx, ok ? 1 : 3, ok ? "Ready" : (!accOk ? "ACC OFF" : "Low Power"),
                    String.format(Locale.US, "ACC %s · %s · FYT ready · Confirm vehicle parked",
                            accOk ? "ON" : "OFF", M3Components.formatSupplyVolts(lastDiag.supply)));
        } else {
            chkVehicle.setState(ctx, 2, linkOpen ? "No live F2 data" : "MCU UART offline",
                    serialStatus + "\nRoute B · Confirm parked, ACC ON and battery > 11 V");
        }
    }

    private String warningKey() {
        StringBuilder sb = new StringBuilder();
        if (!fresh()) sb.append("offline\n");
        for (String w : imageWarnings) sb.append(w).append('\n');
        return sb.toString();
    }

    private void recomputeWarnings() {
        imageWarnings.clear();
        imageWarnings.addAll(fileWarnings);
        if (candidateVersion != null && !candidateVersion.isEmpty()) {
            imageWarnings.addAll(UpdaterRules.versionWarnings(mcuVersion, candidateVersion));
        }
        hasWarnings = !imageWarnings.isEmpty();
        updateWarningBox();
        updateFlashButtonState();
    }

    private void updateWarningBox() {
        String key = warningKey();
        if (!key.equals(lastWarningKey)) {
            lastWarningKey = key;
            if (warningAck.isChecked()) warningAck.setChecked(false);
        }
        if (!needsAck()) {
            warningBox.setVisibility(View.GONE);
            return;
        }
        StringBuilder wb = new StringBuilder();
        if (!fresh()) {
            wb.append("Notice: Live UART telemetry is offline. Confirm the vehicle is parked, ACC is ON, and battery voltage is stable (> 11 V).");
        }
        for (String w : imageWarnings) {
            if (wb.length() > 0) wb.append('\n');
            wb.append("Notice: ").append(w);
        }
        warningText.setText(wb.toString());
        warningBox.setVisibility(View.VISIBLE);
    }

    /** The signature file paired with a picked or staged update image. */
    public File signatureFor(File file) {
        if (file == null) return null;
        return file.equals(stagedFile) ? Staging.signature(ctx) : new File(file.getPath() + ".sig");
    }

    /** SHA-256 of the image accepted by the last successful verification. */
    public String validatedHash() { return validatedHash == null ? "" : validatedHash; }

    /** A copy made by Staging, which keeps the signature elsewhere. */
    public void setStagedAndValidate(File file) {
        stagedFile = file;
        setPathAndValidate(file.getAbsolutePath());
    }

    public void setPathAndValidate(String path) {
        pathInput.setText(path);
        validateCurrentPath();
    }

    public void validateCurrentPath() { validateCurrentPath(true); }

    private void validateCurrentPath(boolean notify) {
        validatedFile = null;
        validatedHash = "";
        validatedPlatform = false;
        validatedAppSize = 0;
        validatedId = -1;
        candidateVersion = null;
        fileWarnings.clear();
        hasWarnings = false;
        imageWarnings.clear();
        warningAck.setChecked(false);
        resultBanner.setVisibility(View.GONE);

        File f = new File(pathInput.getText().toString().trim());
        UpdateValidator.Result res = UpdateValidator.validateFile(f);
        if (!res.valid) {
            overallChip.update(ctx, R.drawable.ic_warning, "Failed", M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
            String why = res.error != null ? res.error : "Validation failed";
            CheckRow failed = why.contains("Family") || why.contains("vectors") ? chkHeader
                    : why.contains("_L7870_") ? chkPlatform
                    : why.contains("OpenFYT") ? chkCrc : chkChecksum;
            for (CheckRow row : new CheckRow[]{chkChecksum, chkHeader, chkPlatform, chkCrc}) {
                if (row == failed) row.setState(ctx, 3, "Failed", why);
                else row.setState(ctx, 0, "Not run", "Stopped at the failed check");
            }
            digestFooter.setText("SHA-256: —");
            updateWarningBox();
            updateFlashButtonState();
            if (notify) actions.onNotify("Verification failed: " + res.error);
            return;
        }

        if (!ReleaseKey.RSA.isEmpty() && !UpdateValidator.signed(f, signatureFor(f), ReleaseKey.RSA)) {
            overallChip.update(ctx, R.drawable.ic_warning, "Signature failed", M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
            digestFooter.setText(signatureFor(f).isFile()
                    ? "The signature does not match this file and the OpenFYT release key"
                    : "No signature. Select the update file together with its .sig file");
            updateWarningBox();
            updateFlashButtonState();
            if (notify) actions.onNotify("Signature verification failed");
            return;
        }
        validatedHash = res.sha256;
        validatedPlatform = res.hasL7870;
        validatedAppSize = res.appSize;
        validatedId = res.imageId;
        validatedFile = f;
        candidateVersion = res.version;
        overallChip.update(ctx, res.hasL7870 ? R.drawable.ic_check_circle : R.drawable.ic_warning,
                res.hasL7870 ? "File OK" : "L7870 required",
                res.hasL7870 ? M3Tokens.SUCCESS_CONTAINER : M3Tokens.WARNING_CONTAINER,
                res.hasL7870 ? M3Tokens.ON_SUCCESS_CONTAINER : M3Tokens.ON_WARNING_CONTAINER);
        chkChecksum.setState(ctx, 1, "Pass", String.format(Locale.US, "%d B (%d blocks · 0xFF checksum)", res.totalSize, res.blocks));
        chkHeader.setState(ctx, 1, "Pass", res.family);
        chkPlatform.setState(ctx, res.hasL7870 ? 1 : 3,
                res.hasL7870 ? "Pass" : "Blocked",
                res.hasL7870 ? res.version
                        : res.version + "\nStructurally valid for " + (res.platform == null ? "an unknown platform" : res.platform)
                            + "; this Companion Route B build accepts L7870 only");
        chkCrc.setState(ctx, 1, res.isOpenFyt ? "CRC-32 OK" : "Stock FYT",
                res.isOpenFyt ? "OpenFYT OFCK CRC-32 verified" : "Stock FYT image (no OFCK block)");
        boolean unsignedLocked = ReleaseKey.RSA.isEmpty() && !ReleaseKey.ALLOW_UNSIGNED_FLASH;
        digestFooter.setText(unsignedLocked
                ? "Flashing locked: signature verification disabled · SHA-256: " + res.sha256
                : (ReleaseKey.RSA.isEmpty() ? "Publisher unverified · " : "Signature verified · ") + "SHA-256: " + res.sha256);

        fileWarnings.clear();
        fileWarnings.addAll(res.warnings);
        if (ReleaseKey.RSA.isEmpty()) {
            fileWarnings.add(0, ReleaseKey.ALLOW_UNSIGNED_FLASH
                    ? "Publisher signature is NOT verified (developer build --allow-unsigned-flash)"
                    : "Update signature verification is disabled in this build; flashing is locked");
        }
        recomputeWarnings();
        if (notify) actions.onNotify(unsignedLocked
                ? "Image checks passed, but flashing is locked: signature verification is disabled in this build"
                : !res.hasL7870 ? "Image is structurally valid, but Companion Route B accepts L7870 only"
                : needsAck() ? "File checks passed — acknowledge safety notices to unlock update"
                : "File checks passed — ready for Route B update");
    }

    private void updateFlashButtonState() {
        boolean signingReady = !ReleaseKey.RSA.isEmpty() || ReleaseKey.ALLOW_UNSIGNED_FLASH;
        boolean ready = !dispatched && signingReady && vehicleReady() && validatedFile != null && validatedPlatform
                && !migrationBlocked()
                && (!needsAck() || warningAck.isChecked());
        M3Components.setPillButtonEnabled(flashBtn, ready);
        if (dispatched) {
            M3Components.setPillButtonLabel(flashBtn, "Update queued · Completion unverified · Reboot before another");
        } else if (!fytReady) {
            M3Components.setPillButtonLabel(flashBtn, "FYT Service Offline (Locked)");
        } else if (!fresh()) {
            M3Components.setPillButtonLabel(flashBtn, "Vehicle Telemetry Offline (Locked)");
        } else if (fresh() && (!lastDiag.acc() || lastDiag.supply < OpenFytProtocol.FLASH_SUPPLY_MIN)) {
            M3Components.setPillButtonLabel(flashBtn, !lastDiag.acc() ? "ACC OFF (Locked)" : "Low Supply Voltage (Locked)");
        } else if (!signingReady) {
            M3Components.setPillButtonLabel(flashBtn, "Signature Verification Disabled (Locked)");
        } else if (validatedFile == null) {
            M3Components.setPillButtonLabel(flashBtn, "Start MCU Update (Locked)");
        } else if (!validatedPlatform) {
            M3Components.setPillButtonLabel(flashBtn, "Unsupported Platform · L7870 Route B Only");
        } else if (migrationBlocked()) {
            M3Components.setPillButtonLabel(flashBtn, "Legacy Layout Upgrade Blocked · Use Default Image");
        } else if (needsAck() && !warningAck.isChecked()) {
            M3Components.setPillButtonLabel(flashBtn, "Acknowledge Safety Notices to Unlock");
        } else {
            M3Components.setPillButtonLabel(flashBtn, "Start MCU Update (Requires Confirmation)");
        }
    }

    private void confirmFlash() {
        final File selected = validatedFile;
        if (!stillReady(selected)) { actions.onNotify("Recheck telemetry and image"); return; }
        EditText confirm = new EditText(ctx);
        confirm.setHint("Type FLASH MCU");
        confirm.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        new AlertDialog.Builder(ctx)
                .setTitle("Confirm MCU Firmware Write")
                .setMessage("Write " + validatedFile.getName()
                        + " to the N32G031 via FYT Route B (cmd 27, sub 3)?\n\n"
                        + "This is at your own risk and can leave the head unit unusable. "
                        + "Continue only if this is listed hardware and you have a stock recovery USB stick for this exact unit.\n\n"
                        + "Keep vehicle parked with stable power and ACC ON. Type FLASH MCU to proceed:")
                .setView(confirm)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Flash MCU", (d, w) -> {
                    if (!"FLASH MCU".equals(confirm.getText().toString().trim())) {
                        resultBanner.setVisibility(View.VISIBLE);
                        resultBanner.setTextColor(M3Tokens.WARNING);
                        resultBanner.setText("Cancelled: confirmation text did not match FLASH MCU.");
                        actions.onNotify("Update cancelled");
                        return;
                    }
                    if (!stillReady(selected)) { actions.onNotify("Update cancelled. Recheck telemetry and image."); return; }
                    showResult(actions.onExecuteRouteBFlash(selected));
                })
                .show();
    }
}
