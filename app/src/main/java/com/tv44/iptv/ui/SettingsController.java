package com.tv44.iptv.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.R;
import com.tv44.iptv.logging.ErrorLogger;
import com.tv44.iptv.network.LanSourceServer;
import com.tv44.iptv.storage.AppPrefs;
import com.tv44.iptv.update.AppUpdater;

import java.io.File;
import java.net.URL;
import java.util.List;
import java.util.Locale;

/**
 * Coordinates all Settings, Source management, LAN QR transfer, Error Log,
 * and OTA App Update dialogs so MainActivity stays focused on playback and TV navigation.
 */
public final class SettingsController {

    public interface Host {
        void onPauseAutoHide();

        void onResumeAutoHide();

        void onLoadSourceRequested(@NonNull String url);

        void onRefreshPlaylistRequested();

        void onPlayDirectLinkRequested(@NonNull String url);

        void onDisplayOptionsChanged();

        void onMaxVideoQualityChanged(int maxHeight);

        void onPendingInstallApk(@NonNull File apkFile);
    }

    private final Activity activity;
    private final AppPrefs prefs;
    private final AppUpdater appUpdater;
    private final Host host;
    @Nullable
    private LanSourceServer activeLanServer;

    public SettingsController(
            @NonNull Activity activity,
            @NonNull AppPrefs prefs,
            @NonNull AppUpdater appUpdater,
            @NonNull Host host) {
        this.activity = activity;
        this.prefs = prefs;
        this.appUpdater = appUpdater;
        this.host = host;
    }

    public void shutdown() {
        stopLanServer();
    }

    public void showSettingsDialog() {
        host.onPauseAutoHide();
        String qualityLabel = formatQualityLabel(prefs.getMaxVideoHeight());
        String[] options = new String[]{
                activity.getString(R.string.setting_play_link),
                activity.getString(R.string.setting_iptv_sources),
                activity.getString(R.string.setting_m3u_source),
                activity.getString(R.string.setting_lan_qr),
                activity.getString(R.string.setting_update_playlist),
                activity.getString(R.string.setting_max_quality, qualityLabel),
                activity.getString(prefs.isAutoPlayLastChannel()
                        ? R.string.setting_auto_play_on
                        : R.string.setting_auto_play_off),
                activity.getString(prefs.isShowChannelLogos()
                        ? R.string.setting_logos_on
                        : R.string.setting_logos_off),
                activity.getString(prefs.isEpgEnabled()
                        ? R.string.setting_epg_on
                        : R.string.setting_epg_off),
                activity.getString(prefs.isErrorLogEnabled()
                        ? R.string.setting_error_log_on
                        : R.string.setting_error_log_off),
                activity.getString(R.string.setting_view_error_log),
                activity.getString(R.string.setting_app_update, BuildConfig.VERSION_NAME)
        };
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.settings_title)
                .setItems(options, (d, which) -> {
                    switch (which) {
                        case 0:
                            showPlayDirectLinkDialog();
                            break;
                        case 1:
                            showSourcesDialog();
                            break;
                        case 2:
                            showAddSourceDialog();
                            break;
                        case 3:
                            showLanQrDialog();
                            break;
                        case 4:
                            host.onRefreshPlaylistRequested();
                            break;
                        case 5:
                            showMaxQualityDialog();
                            break;
                        case 6:
                            prefs.setAutoPlayLastChannel(!prefs.isAutoPlayLastChannel());
                            showSettingsDialog();
                            break;
                        case 7:
                            prefs.setShowChannelLogos(!prefs.isShowChannelLogos());
                            host.onDisplayOptionsChanged();
                            showSettingsDialog();
                            break;
                        case 8:
                            prefs.setEpgEnabled(!prefs.isEpgEnabled());
                            host.onDisplayOptionsChanged();
                            showSettingsDialog();
                            break;
                        case 9:
                            boolean nextLog = !prefs.isErrorLogEnabled();
                            prefs.setErrorLogEnabled(nextLog);
                            Toast.makeText(
                                    activity,
                                    nextLog
                                            ? R.string.error_log_enabled_toast
                                            : R.string.error_log_disabled_toast,
                                    Toast.LENGTH_SHORT).show();
                            break;
                        case 10:
                            showErrorLogDialog();
                            break;
                        case 11:
                            handleAppUpdateClick();
                            break;
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    public void checkForAppUpdate(boolean silent) {
        String updateUrl = prefs.getUpdateUrl();
        if (!isHttpUrl(updateUrl)) {
            if (!silent) {
                showSetUpdateUrlDialog(true);
            }
            return;
        }
        if (!silent) {
            Toast.makeText(activity, R.string.app_update_checking, Toast.LENGTH_SHORT).show();
        }
        appUpdater.checkForUpdate(updateUrl, new AppUpdater.CheckCallback() {
            @Override
            public void onResult(@NonNull AppUpdater.UpdateInfo info) {
                if (activity.isFinishing()) {
                    return;
                }
                if (info.isNewerThan(BuildConfig.VERSION_CODE)) {
                    showUpdateAvailableDialog(info);
                } else if (!silent) {
                    AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                            .setTitle(activity.getString(R.string.setting_app_update, BuildConfig.VERSION_NAME))
                            .setMessage(activity.getString(R.string.app_update_latest, BuildConfig.VERSION_NAME))
                            .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                            .setNegativeButton(R.string.close, null)
                            .create();
                    dialog.setOnDismissListener(d -> host.onResumeAutoHide());
                    dialog.show();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (activity.isFinishing()) {
                    return;
                }
                ErrorLogger.logError(activity, "UPDATE", "Check failed: " + message, null);
                if (!silent) {
                    AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                            .setTitle(activity.getString(R.string.setting_app_update, BuildConfig.VERSION_NAME))
                            .setMessage(activity.getString(R.string.app_update_error, message))
                            .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                            .setNegativeButton(R.string.close, null)
                            .create();
                    dialog.setOnDismissListener(d -> host.onResumeAutoHide());
                    dialog.show();
                }
            }
        });
    }

    private void showLanQrDialog() {
        host.onPauseAutoHide();
        stopLanServer();

        final AlertDialog[] dialogRef = new AlertDialog[1];
        LanSourceServer server = new LanSourceServer(new LanSourceServer.Listener() {
            @Override
            public void onM3uSourceSubmitted(@NonNull String name, @NonNull String url) {
                if (activity.isFinishing()) {
                    return;
                }
                prefs.saveSource(name, url);
                Toast.makeText(activity, R.string.lan_source_received, Toast.LENGTH_SHORT).show();
                if (dialogRef[0] != null && dialogRef[0].isShowing()) {
                    dialogRef[0].dismiss();
                }
                host.onLoadSourceRequested(url);
            }

            @Override
            public void onDirectStreamSubmitted(@NonNull String url) {
                if (activity.isFinishing()) {
                    return;
                }
                Toast.makeText(activity, R.string.lan_direct_received, Toast.LENGTH_SHORT).show();
                if (dialogRef[0] != null && dialogRef[0].isShowing()) {
                    dialogRef[0].dismiss();
                }
                host.onPlayDirectLinkRequested(url);
            }
        });

        String lanUrl = server.start();
        if (lanUrl == null) {
            Toast.makeText(activity, R.string.lan_qr_unavailable, Toast.LENGTH_LONG).show();
            host.onResumeAutoHide();
            return;
        }
        activeLanServer = server;

        int pad = dp(16);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        Bitmap qrBmp = QrCodeGenerator.generateBitmap(lanUrl, dp(190));
        if (qrBmp != null) {
            ImageView qrView = new ImageView(activity);
            qrView.setContentDescription(activity.getString(R.string.qr_desc));
            qrView.setImageBitmap(qrBmp);
            qrView.setBackgroundColor(Color.WHITE);
            int qrPad = dp(6);
            qrView.setPadding(qrPad, qrPad, qrPad, qrPad);
            LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(dp(190), dp(190));
            container.addView(qrView, qrLp);
        }

        TextView desc = new TextView(activity);
        desc.setText(activity.getString(R.string.lan_qr_desc, lanUrl));
        desc.setTextColor(Color.parseColor("#E0EEFF"));
        desc.setTextSize(13f);
        desc.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(12);
        container.addView(desc, descLp);

        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.lan_qr_title)
                .setView(container)
                .setNegativeButton(R.string.close, null)
                .create();
        dialogRef[0] = dialog;
        dialog.setOnDismissListener(d -> {
            stopLanServer();
            host.onResumeAutoHide();
        });
        dialog.show();
    }

    private void stopLanServer() {
        LanSourceServer srv = activeLanServer;
        activeLanServer = null;
        if (srv != null) {
            srv.stop();
        }
    }

    private void showMaxQualityDialog() {
        host.onPauseAutoHide();
        int[] values = {0, 1080, 720, 480};
        String[] labels = {
                activity.getString(R.string.quality_auto),
                activity.getString(R.string.quality_1080),
                activity.getString(R.string.quality_720),
                activity.getString(R.string.quality_480)
        };
        int current = prefs.getMaxVideoHeight();
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) {
                checked = i;
                break;
            }
        }
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.quality_dialog_title)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    int chosen = values[which];
                    prefs.setMaxVideoHeight(chosen);
                    host.onMaxVideoQualityChanged(chosen);
                    Toast.makeText(
                            activity,
                            activity.getString(R.string.quality_saved_toast, labels[which]),
                            Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showSourcesDialog() {
        host.onPauseAutoHide();
        List<AppPrefs.IptvSource> sources = prefs.getSources();
        if (sources.isEmpty()) {
            Toast.makeText(activity, R.string.recent_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            AppPrefs.IptvSource src = sources.get(i);
            labels[i] = src.name + "\n" + src.url;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.recent_dialog_title)
                .setItems(labels, (dialog, which) -> {
                    AppPrefs.IptvSource chosen = sources.get(which);
                    host.onLoadSourceRequested(chosen.url);
                })
                .setNeutralButton(R.string.add_source, (dialog, which) -> showAddSourceDialog())
                .setNegativeButton(R.string.cancel, null);
        if (sources.size() > 1) {
            builder.setPositiveButton(R.string.remove_source, (dialog, which) -> showRemoveSourceDialog());
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showRemoveSourceDialog() {
        host.onPauseAutoHide();
        List<AppPrefs.IptvSource> sources = prefs.getSources();
        if (sources.isEmpty()) {
            return;
        }
        String[] labels = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            AppPrefs.IptvSource src = sources.get(i);
            labels[i] = src.name + "\n" + src.url;
        }
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.remove_source_title)
                .setItems(labels, (d, which) -> {
                    AppPrefs.IptvSource target = sources.get(which);
                    prefs.removeSource(target.url);
                    Toast.makeText(
                            activity,
                            activity.getString(R.string.source_removed, target.name),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showAddSourceDialog() {
        host.onPauseAutoHide();
        int pad = dp(16);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText nameInput = new EditText(activity);
        nameInput.setHint(R.string.source_name_hint);
        nameInput.setSingleLine(true);
        container.addView(nameInput);

        EditText linkInput = new EditText(activity);
        linkInput.setHint(R.string.source_url_hint);
        linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        linkInput.setSingleLine(true);
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        linkParams.topMargin = pad / 2;
        container.addView(linkInput, linkParams);

        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.add_source_title)
                .setView(container)
                .setPositiveButton(R.string.add_and_load, null)
                .setNegativeButton(R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> {
            Button addBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            addBtn.setOnClickListener(v -> {
                String sourceUrl = linkInput.getText().toString().trim();
                if (!isHttpUrl(sourceUrl)) {
                    linkInput.setError(activity.getString(R.string.invalid_playlist_url));
                    linkInput.requestFocus();
                    return;
                }
                String sourceName = nameInput.getText().toString().trim();
                hideKeyboard(linkInput);
                prefs.saveSource(sourceName, sourceUrl);
                dialog.dismiss();
                host.onLoadSourceRequested(sourceUrl);
            });
            linkInput.requestFocus();
        });
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showPlayDirectLinkDialog() {
        host.onPauseAutoHide();
        int pad = dp(16);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText streamInput = new EditText(activity);
        streamInput.setHint(R.string.play_link_hint);
        streamInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        streamInput.setSingleLine(true);
        container.addView(streamInput);

        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.play_link_dialog_title)
                .setView(container)
                .setPositiveButton(R.string.play_now, null)
                .setNegativeButton(R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> {
            Button playNowBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            playNowBtn.setOnClickListener(v -> {
                String streamUrl = streamInput.getText().toString().trim();
                if (!isValidStreamUrl(streamUrl)) {
                    streamInput.setError(activity.getString(R.string.invalid_stream_url));
                    streamInput.requestFocus();
                    return;
                }
                hideKeyboard(streamInput);
                dialog.dismiss();
                host.onPlayDirectLinkRequested(streamUrl);
            });
            streamInput.requestFocus();
        });
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showErrorLogDialog() {
        host.onPauseAutoHide();
        int pad = dp(14);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, 0);

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220));
        TextView logText = new TextView(activity);
        String logs = ErrorLogger.readLogs(activity);
        logText.setText(logs.trim().isEmpty() ? activity.getString(R.string.error_log_empty) : logs);
        logText.setTextColor(Color.parseColor("#D8E6F5"));
        logText.setTextSize(11f);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        scrollView.addView(logText);
        root.addView(scrollView, scrollParams);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(10);

        Button saveBtn = createLogActionButton(R.string.error_log_save, Color.WHITE);
        Button copyBtn = createLogActionButton(R.string.error_log_copy, Color.WHITE);
        Button clearBtn = createLogActionButton(R.string.error_log_clear, Color.parseColor("#FF8A80"));

        LinearLayout.LayoutParams firstLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        nextLp.leftMargin = dp(6);
        actionRow.addView(saveBtn, firstLp);
        actionRow.addView(copyBtn, nextLp);
        actionRow.addView(clearBtn, nextLp);
        root.addView(actionRow, rowParams);

        saveBtn.setOnClickListener(v -> {
            String path = ErrorLogger.exportLogs(activity);
            if (path != null) {
                Toast.makeText(activity, activity.getString(R.string.error_log_saved, path), Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(activity, R.string.error_log_save_failed, Toast.LENGTH_SHORT).show();
            }
        });
        copyBtn.setOnClickListener(v -> {
            String current = ErrorLogger.readLogs(activity);
            if (current.trim().isEmpty()) {
                Toast.makeText(activity, R.string.error_log_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("TV4 IPTV Error Log", current));
                Toast.makeText(activity, R.string.error_log_copied, Toast.LENGTH_SHORT).show();
            }
        });
        clearBtn.setOnClickListener(v -> {
            ErrorLogger.clearLogs(activity);
            logText.setText(R.string.error_log_empty);
            Toast.makeText(activity, R.string.error_log_cleared, Toast.LENGTH_SHORT).show();
        });

        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.error_log_dialog_title)
                .setView(root)
                .setNegativeButton(R.string.close, null)
                .create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void handleAppUpdateClick() {
        if (!isHttpUrl(prefs.getUpdateUrl())) {
            showSetUpdateUrlDialog(true);
        } else {
            checkForAppUpdate(false);
        }
    }

    private void showSetUpdateUrlDialog(boolean checkAfterSave) {
        host.onPauseAutoHide();
        int pad = dp(16);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText updateUrlInput = new EditText(activity);
        updateUrlInput.setHint(R.string.app_update_url_hint);
        updateUrlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        updateUrlInput.setSingleLine(true);
        updateUrlInput.setText(prefs.getUpdateUrl());
        container.addView(updateUrlInput);

        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(R.string.app_update_url_title)
                .setView(container)
                .setPositiveButton(R.string.app_update_save_and_check, null)
                .setNegativeButton(R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> {
            Button saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            saveBtn.setOnClickListener(v -> {
                String url = updateUrlInput.getText().toString().trim();
                if (!isHttpUrl(url)) {
                    updateUrlInput.setError(activity.getString(R.string.invalid_playlist_url));
                    updateUrlInput.requestFocus();
                    return;
                }
                hideKeyboard(updateUrlInput);
                prefs.setUpdateUrl(url);
                dialog.dismiss();
                if (checkAfterSave) {
                    checkForAppUpdate(false);
                }
            });
            updateUrlInput.requestFocus();
        });
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void showUpdateAvailableDialog(@NonNull AppUpdater.UpdateInfo info) {
        host.onPauseAutoHide();
        String notes = info.changelog.isEmpty() ? "" : "\n\n" + info.changelog;
        String body = activity.getString(
                R.string.app_update_available_body,
                BuildConfig.VERSION_NAME,
                info.versionName,
                notes);
        AlertDialog dialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(activity.getString(R.string.app_update_available_title, info.versionName))
                .setMessage(body)
                .setPositiveButton(R.string.app_update_download_install, (d, w) -> startApkDownload(info))
                .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                .setNegativeButton(R.string.app_update_later, null)
                .create();
        dialog.setOnDismissListener(d -> host.onResumeAutoHide());
        dialog.show();
    }

    private void startApkDownload(@NonNull AppUpdater.UpdateInfo info) {
        host.onPauseAutoHide();
        int pad = dp(16);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView progressText = new TextView(activity);
        progressText.setTextColor(Color.parseColor("#E0EEFF"));
        progressText.setTextSize(13f);
        progressText.setText(activity.getString(R.string.app_update_downloading_unknown, 0.0f));
        container.addView(progressText);

        ProgressBar progressBar = new ProgressBar(
                activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = dp(10);
        container.addView(progressBar, barParams);

        AlertDialog progressDialog = new AlertDialog.Builder(activity, R.style.GlassDialogTheme)
                .setTitle(activity.getString(R.string.app_update_downloading_title, info.versionName))
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (d, w) -> appUpdater.cancelDownload())
                .create();
        progressDialog.setOnDismissListener(d -> host.onResumeAutoHide());
        progressDialog.show();

        appUpdater.downloadApk(activity, info.apkUrl, new AppUpdater.DownloadCallback() {
            @Override
            public void onProgress(long downloadedBytes, long totalBytes) {
                if (activity.isFinishing() || !progressDialog.isShowing()) {
                    return;
                }
                float dlMb = downloadedBytes / (1024f * 1024f);
                if (totalBytes > 0) {
                    int pct = (int) Math.min(100, (downloadedBytes * 100L) / totalBytes);
                    float totalMb = totalBytes / (1024f * 1024f);
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(pct);
                    progressText.setText(activity.getString(
                            R.string.app_update_downloading_progress, pct, dlMb, totalMb));
                } else {
                    progressBar.setIndeterminate(true);
                    progressText.setText(activity.getString(R.string.app_update_downloading_unknown, dlMb));
                }
            }

            @Override
            public void onSuccess(@NonNull File apkFile) {
                if (activity.isFinishing()) {
                    return;
                }
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                boolean launched = AppUpdater.installApk(activity, apkFile);
                if (!launched) {
                    host.onPendingInstallApk(apkFile);
                    Toast.makeText(activity, R.string.app_update_grant_install, Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (activity.isFinishing()) {
                    return;
                }
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                ErrorLogger.logError(activity, "UPDATE", "Download failed: " + message, null);
                Toast.makeText(
                        activity,
                        activity.getString(R.string.app_update_download_failed, message),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    @NonNull
    private Button createLogActionButton(int textRes, int textColor) {
        Button btn = new Button(activity);
        btn.setText(textRes);
        btn.setBackgroundResource(R.drawable.bg_button_tv);
        btn.setTextColor(textColor);
        btn.setAllCaps(false);
        return btn;
    }

    @NonNull
    private String formatQualityLabel(int maxHeight) {
        switch (maxHeight) {
            case 1080:
                return "1080p";
            case 720:
                return "720p";
            case 480:
                return "480p";
            default:
                return activity.getString(R.string.quality_auto);
        }
    }

    private void hideKeyboard(@NonNull View view) {
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private int dp(int value) {
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static boolean isHttpUrl(@NonNull String value) {
        if (value.isEmpty()) {
            return false;
        }
        try {
            String scheme = new URL(value).getProtocol().toLowerCase(Locale.US);
            return "http".equals(scheme) || "https".equals(scheme);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isValidStreamUrl(@NonNull String value) {
        if (value.isEmpty()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.US);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://");
    }
}
