package org.openfyt.companion;

import android.app.AlertDialog;
import android.content.Context;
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
        String onExecuteRouteBFlash(File validatedFile);
        void onNotify(String message);
    }

    public final LinearLayout root;
    private final Context ctx;
    private final Actions actions;

    private final EditText pathInput;
    private final M3Components.StatusChip overallChip;
    private final CheckRow chkVehicle, chkChecksum, chkHeader, chkPlatform, chkCrc;
    private final TextView digestFooter;
    private final LinearLayout warningBox;
    private final TextView warningText;
    private final CheckBox warningAck;
    private final LinearLayout flashBtn;
    private final TextView resultBanner;

    private File validatedFile;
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

        // --- Left Column (45%): Step 1 Image Selection & Safety Notice ---
        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(M3Components.weightParams(0.45f, 0));

        LinearLayout selectCard = M3Components.tonalCard(ctx, M3Tokens.SURFACE_CONTAINER, M3Tokens.R_LG, 16);
        selectCard.addView(M3Components.text(ctx, "1. Select Firmware Image", M3Tokens.TYPE_TITLE_MD, M3Tokens.ON_SURFACE, true));
        M3Components.addGap(ctx, selectCard, 6);
        selectCard.addView(M3Components.text(ctx,
                "Pick a Stm32ud.bin update package from storage or enter a local path to run pre-flight verification.",
                M3Tokens.TYPE_BODY_MD, M3Tokens.ON_SURFACE_VARIANT, false));
        M3Components.addGap(ctx, selectCard, 12);

        pathInput = new EditText(ctx);
        pathInput.setText("/sdcard/Stm32ud.bin");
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
        chkChecksum = new CheckRow(ctx, "Checksum & 56 KiB Size Limit", "Awaiting firmware file");
        chkHeader = new CheckRow(ctx, "N32G031 Header & Cortex-M0 Vectors", "Family signature and Thumb reset vector");
        chkPlatform = new CheckRow(ctx, "Platform Tag (_L7870_)", "Checks the platform tag, not your board or wiring");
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
        warningAck.setText("I confirm this variant tag matches my head-unit hardware");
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
        resultBanner.setVisibility(View.GONE);
        right.addView(resultBanner);

        cols.addView(right);
        root.addView(cols);
        refreshVehicleCheck();
    }

    public void updateFytReady(boolean ready) {
        this.fytReady = ready;
        refreshVehicleCheck();
        updateFlashButtonState();
    }

    public void updateDiag(OpenFytProtocol.DiagSnapshot d) {
        this.lastDiag = d;
        refreshVehicleCheck();
        updateFlashButtonState();
    }

    private void refreshVehicleCheck() {
        if (!fytReady) {
            chkVehicle.setState(ctx, 3, "Offline", "FYT system service unavailable — Route B requires com.syu.ms");
            return;
        }
        if (lastDiag != null) {
            boolean accOk = lastDiag.acc();
            boolean voltOk = lastDiag.supply >= 115;
            boolean ok = accOk && voltOk;
            chkVehicle.setState(ctx, ok ? 1 : 3, ok ? "Ready" : (!accOk ? "ACC OFF" : "Low Power"),
                    String.format(Locale.US, "ACC %s · %s · FYT ready · Confirm vehicle parked",
                            accOk ? "ON" : "OFF", M3Components.formatSupplyVolts(lastDiag.supply)));
        } else {
            chkVehicle.setState(ctx, 1, "Service OK", "FYT service ready · Confirm vehicle parked & ACC ON");
        }
    }

    public void setPathAndValidate(String path) {
        pathInput.setText(path);
        validateCurrentPath();
    }

    public void validateCurrentPath() {
        validatedFile = null;
        hasWarnings = false;
        warningAck.setChecked(false);
        warningBox.setVisibility(View.GONE);
        resultBanner.setVisibility(View.GONE);

        File f = new File(pathInput.getText().toString().trim());
        UpdateValidator.Result res = UpdateValidator.validateFile(f);
        if (!res.valid) {
            overallChip.update(ctx, R.drawable.ic_warning, "Failed", M3Tokens.ERROR_CONTAINER, M3Tokens.ON_ERROR_CONTAINER);
            chkChecksum.setState(ctx, 3, "Failed", res.error != null ? res.error : "Validation failed");
            chkHeader.setState(ctx, 0, "Blocked", "Resolve validation error above");
            chkPlatform.setState(ctx, 0, "Blocked", "—");
            chkCrc.setState(ctx, 0, "Blocked", "—");
            digestFooter.setText("SHA-256: —");
            updateFlashButtonState();
            actions.onNotify("Verification failed: " + res.error);
            return;
        }

        validatedFile = f;
        overallChip.update(ctx, R.drawable.ic_check_circle, "File OK", M3Tokens.SUCCESS_CONTAINER, M3Tokens.ON_SUCCESS_CONTAINER);
        chkChecksum.setState(ctx, 1, "Pass", String.format(Locale.US, "%d B (%d blocks · 0xFF checksum)", res.totalSize, res.blocks));
        chkHeader.setState(ctx, 1, "Pass", res.family);
        chkPlatform.setState(ctx, 1, "Pass", res.version);
        chkCrc.setState(ctx, 1, res.isOpenFyt ? "CRC-32 OK" : "Stock FYT",
                res.isOpenFyt ? "OpenFYT OFCK CRC-32 verified" : "Stock FYT image (no OFCK block)");
        digestFooter.setText("SHA-256: " + res.sha256);

        if (!res.warnings.isEmpty()) {
            hasWarnings = true;
            StringBuilder wb = new StringBuilder();
            for (int i = 0; i < res.warnings.size(); i++) {
                if (i > 0) wb.append('\n');
                wb.append("Variant notice: ").append(res.warnings.get(i));
            }
            warningText.setText(wb.toString());
            warningBox.setVisibility(View.VISIBLE);
        }

        updateFlashButtonState();
        actions.onNotify(hasWarnings ? "File checks passed — acknowledge variant notice to unlock update"
                : "File checks passed — ready for Route B update");
    }

    private void updateFlashButtonState() {
        boolean vehicleOk = fytReady && (lastDiag == null || (lastDiag.acc() && lastDiag.supply >= 115));
        boolean ready = vehicleOk && validatedFile != null && (!hasWarnings || warningAck.isChecked());
        M3Components.setPillButtonEnabled(flashBtn, ready);
        if (!fytReady) {
            M3Components.setPillButtonLabel(flashBtn, "FYT Service Offline (Locked)");
        } else if (lastDiag != null && (!lastDiag.acc() || lastDiag.supply < 115)) {
            M3Components.setPillButtonLabel(flashBtn, !lastDiag.acc() ? "ACC OFF (Locked)" : "Low Supply Voltage (Locked)");
        } else if (validatedFile == null) {
            M3Components.setPillButtonLabel(flashBtn, "Start MCU Update (Locked)");
        } else if (hasWarnings && !warningAck.isChecked()) {
            M3Components.setPillButtonLabel(flashBtn, "Acknowledge Variant Notice to Unlock");
        } else {
            M3Components.setPillButtonLabel(flashBtn, "Start MCU Update (Requires Confirmation)");
        }
    }

    private void confirmFlash() {
        if (validatedFile == null) return;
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
                    String status = actions.onExecuteRouteBFlash(validatedFile);
                    boolean ok = status.startsWith("OK:");
                    resultBanner.setVisibility(View.VISIBLE);
                    resultBanner.setTextColor(ok ? M3Tokens.PRIMARY : M3Tokens.ERROR);
                    resultBanner.setText(status);
                    actions.onNotify(ok ? "Route B update started via FYT service" : "Update refused or failed");
                })
                .show();
    }
}
