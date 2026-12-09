package com.tv44.iptv;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.FrameworkMediaDrm;
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback;
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback;
import androidx.media3.exoplayer.drm.MediaDrmCallback;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.tv44.iptv.logging.ErrorLogger;
import com.tv44.iptv.model.Channel;
import com.tv44.iptv.network.PlaylistRepository;
import com.tv44.iptv.player.CencDecryptingDataSource;
import com.tv44.iptv.player.ClearKeyHelper;
import com.tv44.iptv.player.StreamMimeHelper;
import com.tv44.iptv.storage.AppPrefs;
import com.tv44.iptv.ui.ChannelAdapter;
import com.tv44.iptv.ui.GroupAdapter;
import com.tv44.iptv.update.AppUpdater;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@UnstableApi
public class MainActivity extends AppCompatActivity {
    private static final String GROUP_ALL = "__ALL__";
    private static final String GROUP_FAVORITES = "__FAV__";
    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final long AUTO_HIDE_DELAY_MS = 7000L;
    private static final long OSD_HIDE_DELAY_MS = 4000L;
    private static final int MAX_RETRIES = 3;

    private final List<Channel> allChannels = new ArrayList<>();
    private final List<Channel> filteredChannels = new ArrayList<>();
    private final List<String> pendingMimeCandidates = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AppPrefs prefs;
    private PlaylistRepository playlistRepository;
    private AppUpdater appUpdater;
    @Nullable
    private File pendingInstallApk;

    private View chromeOverlay;
    private View videoContainer;
    private PlayerView playerView;
    private TextView emptyVideoHint;
    private ProgressBar bufferingIndicator;
    private View channelOsd;
    private TextView osdChannelTitle;
    private TextView osdChannelMeta;

    private EditText searchInput;
    private TextView statusText;
    private RecyclerView groupList;
    private RecyclerView channelList;

    private ChannelAdapter channelAdapter;
    private GroupAdapter groupAdapter;

    @Nullable
    private ExoPlayer player;
    @Nullable
    private Channel currentChannel;
    @Nullable
    private Channel focusedChannel;

    private String selectedGroupId = GROUP_ALL;
    private boolean isChromeVisible = true;
    private int mimeCandidateIndex = 0;
    private int retryCount = 0;
    private int videoWidth = 0;
    private int videoHeight = 0;
    private long lastBackPressMs = 0L;

    private final Runnable autoHideRunnable = this::hideChrome;
    private final Runnable osdHideRunnable = () -> {
        if (channelOsd != null) {
            channelOsd.setVisibility(View.GONE);
        }
    };
    private final Runnable retryRunnable = this::retryCurrentChannel;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = new AppPrefs(this);
        playlistRepository = new PlaylistRepository();
        appUpdater = new AppUpdater();

        bindViews();
        setupLists();
        setupActions();
        initPlayer();

        String savedUrl = prefs.getPlaylistUrl();
        if (!savedUrl.isEmpty()) {
            loadPlaylistInternal(savedUrl, false, false);
        } else {
            channelList.requestFocus();
        }
        if (isHttpUrl(prefs.getUpdateUrl())) {
            checkForAppUpdate(true);
        }
    }

    private void bindViews() {
        chromeOverlay = findViewById(R.id.chromeOverlay);
        videoContainer = findViewById(R.id.videoContainer);
        playerView = findViewById(R.id.playerView);
        emptyVideoHint = findViewById(R.id.emptyVideoHint);
        bufferingIndicator = findViewById(R.id.bufferingIndicator);
        channelOsd = findViewById(R.id.channelOsd);
        osdChannelTitle = findViewById(R.id.osdChannelTitle);
        osdChannelMeta = findViewById(R.id.osdChannelMeta);

        TextView appTitle = findViewById(R.id.appTitle);
        appTitle.setText(getString(R.string.app_name) + " v" + BuildConfig.VERSION_NAME);
        searchInput = findViewById(R.id.searchInput);
        statusText = findViewById(R.id.statusText);
        groupList = findViewById(R.id.groupList);
        channelList = findViewById(R.id.channelList);
    }

    private void setupLists() {
        groupAdapter = new GroupAdapter(group -> {
            selectedGroupId = group.id;
            rebuildGroupsAndFilter();
            resetAutoHideTimer();
        });
        groupList.setLayoutManager(
                new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        groupList.setAdapter(groupAdapter);

        channelAdapter = new ChannelAdapter(new ChannelAdapter.Listener() {
            @Override
            public void onChannelClick(@NonNull Channel channel) {
                playChannel(channel);
            }

            @Override
            public void onChannelLongClick(@NonNull Channel channel) {
                toggleFavoriteFor(channel);
            }

            @Override
            public void onChannelFocus(@NonNull Channel channel, int position) {
                focusedChannel = channel;
                resetAutoHideTimer();
            }
        });
        channelList.setLayoutManager(new LinearLayoutManager(this));
        channelList.setAdapter(channelAdapter);
    }

    private void setupActions() {
        Button updateButton = findViewById(R.id.updateButton);
        Button settingsButton = findViewById(R.id.settingsButton);
        Button fullscreenButton = findViewById(R.id.fullscreenButton);
        Button favoriteToggleButton = findViewById(R.id.favoriteToggleButton);

        updateButton.setOnClickListener(v -> refreshCurrentPlaylist());
        settingsButton.setOnClickListener(v -> showSettingsDialog());
        fullscreenButton.setOnClickListener(v -> {
            if (currentChannel != null) {
                hideChrome();
            } else {
                Toast.makeText(this, R.string.no_channel_selected, Toast.LENGTH_SHORT).show();
            }
        });
        favoriteToggleButton.setOnClickListener(v -> {
            Channel target = focusedChannel != null ? focusedChannel : currentChannel;
            if (target != null) {
                toggleFavoriteFor(target);
            } else {
                Toast.makeText(this, R.string.no_channel_selected, Toast.LENGTH_SHORT).show();
            }
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(searchInput);
                channelList.requestFocus();
                return true;
            }
            return false;
        });

        videoContainer.setOnClickListener(v -> {
            if (isChromeVisible && currentChannel != null) {
                hideChrome();
            } else {
                showChrome(true);
            }
        });
    }

    private void initPlayer() {
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true);
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(10_000, 30_000, 1_500, 3_000)
                .build();
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build();

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (currentChannel == null) {
                    return;
                }
                if (playbackState == Player.STATE_BUFFERING) {
                    bufferingIndicator.setVisibility(View.VISIBLE);
                    String msg = getString(R.string.status_buffering, currentChannel.name);
                    statusText.setText(msg);
                    updateOsd(msg);
                } else if (playbackState == Player.STATE_READY) {
                    bufferingIndicator.setVisibility(View.GONE);
                    retryCount = 0;
                    mainHandler.removeCallbacks(retryRunnable);
                    String msg = buildPlayingStatus(currentChannel);
                    statusText.setText(msg);
                    updateOsd(msg);
                    scheduleAutoHide();
                } else if (playbackState == Player.STATE_ENDED) {
                    bufferingIndicator.setVisibility(View.GONE);
                    String msg = getString(R.string.status_paused, currentChannel.name);
                    statusText.setText(msg);
                    updateOsd(msg);
                }
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width;
                    videoHeight = videoSize.height;
                    if (currentChannel != null && player != null
                            && player.getPlaybackState() == Player.STATE_READY) {
                        String msg = buildPlayingStatus(currentChannel);
                        statusText.setText(msg);
                        if (channelOsd.getVisibility() == View.VISIBLE) {
                            osdChannelMeta.setText(buildOsdMeta(currentChannel, msg));
                        }
                    }
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (currentChannel == null) {
                    bufferingIndicator.setVisibility(View.GONE);
                    return;
                }
                if (isFormatError(error) && mimeCandidateIndex + 1 < pendingMimeCandidates.size()) {
                    mimeCandidateIndex++;
                    prepareCurrentCandidate();
                    return;
                }
                bufferingIndicator.setVisibility(View.GONE);
                int httpCode = extractHttpErrorCode(error);
                boolean drmUnsupported = error.errorCode == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED
                        || error.errorCode == PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED
                        || error.errorCode == PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION;
                boolean terminalError = drmUnsupported || httpCode == 403 || httpCode == 404 || httpCode == 410;
                if (!terminalError && retryCount < MAX_RETRIES) {
                    retryCount++;
                    long delayMs = 2000L * retryCount;
                    String msg = getString(
                            R.string.status_reconnecting,
                            retryCount,
                            MAX_RETRIES,
                            currentChannel.name);
                    statusText.setText(msg);
                    updateOsd(msg);
                    mainHandler.removeCallbacks(retryRunnable);
                    mainHandler.postDelayed(retryRunnable, delayMs);
                } else {
                    String detailCode = httpCode > 0
                            ? "HTTP " + httpCode
                            : error.getErrorCodeName();
                    ErrorLogger.logError(
                            MainActivity.this,
                            "PLAYER",
                            "Channel=" + currentChannel.name
                                    + " | URL=" + currentChannel.url
                                    + " | Code=" + detailCode
                                    + " | DRM=" + (currentChannel.drmScheme != null ? currentChannel.drmScheme : "-")
                                    + " | Ref=" + (currentChannel.referrer != null ? currentChannel.referrer : "-")
                                    + " | Origin=" + (currentChannel.origin != null ? currentChannel.origin : "-"),
                            error);
                    String msg;
                    if (drmUnsupported) {
                        msg = getString(R.string.status_playback_drm_unsupported);
                    } else if (httpCode == 403) {
                        msg = getString(R.string.status_playback_403);
                    } else if (httpCode == 404 || httpCode == 410) {
                        msg = getString(R.string.status_playback_404);
                    } else {
                        msg = getString(R.string.status_playback_error, detailCode);
                    }
                    statusText.setText(msg);
                    updateOsd(msg);
                }
            }
        });

        playerView.setPlayer(player);
    }

    private void refreshCurrentPlaylist() {
        String targetUrl = prefs.getPlaylistUrl();
        if (!isHttpUrl(targetUrl)) {
            statusText.setText(R.string.invalid_playlist_url);
            return;
        }
        loadPlaylistInternal(targetUrl, true, true);
    }

    private void loadPlaylistInternal(
            @NonNull String playlistUrl,
            boolean userInitiated,
            boolean isRefresh) {
        statusText.setText(isRefresh ? R.string.updating_playlist : R.string.loading_playlist);
        playlistRepository.loadPlaylist(playlistUrl, new PlaylistRepository.Callback() {
            @Override
            public void onSuccess(@NonNull String url, @NonNull List<Channel> channels) {
                if (isFinishing()) {
                    return;
                }
                allChannels.clear();
                allChannels.addAll(channels);
                prefs.savePlaylistUrl(url);
                selectedGroupId = GROUP_ALL;
                rebuildGroupsAndFilter();
                if (isRefresh) {
                    Toast.makeText(
                            MainActivity.this,
                            getString(R.string.updated_playlist_toast, channels.size()),
                            Toast.LENGTH_SHORT).show();
                }

                String lastChannelUrl = prefs.getLastChannelUrl();
                int targetPos = channelAdapter.findPositionByUrl(lastChannelUrl);
                if (targetPos < 0 && !filteredChannels.isEmpty()) {
                    targetPos = 0;
                }
                if (targetPos >= 0) {
                    int focusPos = targetPos;
                    channelList.scrollToPosition(focusPos);
                    if (userInitiated || currentChannel == null) {
                        channelList.post(() -> {
                            RecyclerView.ViewHolder vh = channelList.findViewHolderForAdapterPosition(focusPos);
                            if (vh != null) {
                                vh.itemView.requestFocus();
                            } else {
                                channelList.requestFocus();
                            }
                        });
                    }
                }
            }

            @Override
            public void onError(
                    @NonNull String url,
                    @NonNull PlaylistRepository.ErrorType type,
                    @Nullable String detail) {
                if (isFinishing()) {
                    return;
                }
                String reason;
                switch (type) {
                    case CANCELLED:
                        reason = getString(R.string.playlist_cancelled);
                        break;
                    case TOO_LARGE:
                        reason = getString(R.string.playlist_too_large);
                        break;
                    case EMPTY:
                        reason = getString(R.string.playlist_empty);
                        break;
                    case HTTP:
                        reason = getString(R.string.http_error, detail != null ? detail : "");
                        break;
                    default:
                        reason = detail != null && !detail.isEmpty()
                                ? detail
                                : getString(R.string.playlist_failed);
                        break;
                }
                if (type != PlaylistRepository.ErrorType.CANCELLED) {
                    ErrorLogger.logError(
                            MainActivity.this,
                            "PLAYLIST",
                            "URL=" + url + " | Type=" + type + " | Detail=" + reason,
                            null);
                }
                statusText.setText(getString(R.string.status_playlist_error, reason));
            }
        });
    }

    private void showSettingsDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        boolean logEnabled = prefs.isErrorLogEnabled();
        String[] options = new String[]{
                getString(R.string.setting_play_link),
                getString(R.string.setting_iptv_sources),
                getString(R.string.setting_m3u_source),
                getString(R.string.setting_update_playlist),
                getString(logEnabled
                        ? R.string.setting_error_log_on
                        : R.string.setting_error_log_off),
                getString(R.string.setting_view_error_log),
                getString(R.string.setting_app_update, BuildConfig.VERSION_NAME)
        };
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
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
                            refreshCurrentPlaylist();
                            break;
                        case 4:
                            boolean next = !prefs.isErrorLogEnabled();
                            prefs.setErrorLogEnabled(next);
                            Toast.makeText(
                                    this,
                                    next
                                            ? R.string.error_log_enabled_toast
                                            : R.string.error_log_disabled_toast,
                                    Toast.LENGTH_SHORT).show();
                            break;
                        case 5:
                            showErrorLogDialog();
                            break;
                        case 6:
                            handleAppUpdateClick();
                            break;
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void handleAppUpdateClick() {
        String updateUrl = prefs.getUpdateUrl();
        if (!isHttpUrl(updateUrl)) {
            showSetUpdateUrlDialog(true);
        } else {
            checkForAppUpdate(false);
        }
    }

    private void showSetUpdateUrlDialog(boolean checkAfterSave) {
        mainHandler.removeCallbacks(autoHideRunnable);
        int pad = dp(16);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText updateUrlInput = new EditText(this);
        updateUrlInput.setHint(R.string.app_update_url_hint);
        updateUrlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        updateUrlInput.setSingleLine(true);
        updateUrlInput.setText(prefs.getUpdateUrl());
        container.addView(updateUrlInput);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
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
                    updateUrlInput.setError(getString(R.string.invalid_playlist_url));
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
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void checkForAppUpdate(boolean silent) {
        String updateUrl = prefs.getUpdateUrl();
        if (!isHttpUrl(updateUrl)) {
            if (!silent) {
                showSetUpdateUrlDialog(true);
            }
            return;
        }
        if (!silent) {
            Toast.makeText(this, R.string.app_update_checking, Toast.LENGTH_SHORT).show();
        }
        appUpdater.checkForUpdate(updateUrl, new AppUpdater.CheckCallback() {
            @Override
            public void onResult(@NonNull AppUpdater.UpdateInfo info) {
                if (isFinishing()) {
                    return;
                }
                if (info.isNewerThan(BuildConfig.VERSION_CODE)) {
                    showUpdateAvailableDialog(info);
                } else if (!silent) {
                    AlertDialog dialog = new AlertDialog.Builder(MainActivity.this, R.style.GlassDialogTheme)
                            .setTitle(getString(R.string.setting_app_update, BuildConfig.VERSION_NAME))
                            .setMessage(getString(R.string.app_update_latest, BuildConfig.VERSION_NAME))
                            .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                            .setNegativeButton(R.string.close, null)
                            .create();
                    dialog.setOnDismissListener(d -> scheduleAutoHide());
                    dialog.show();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (isFinishing()) {
                    return;
                }
                ErrorLogger.logError(MainActivity.this, "UPDATE", "Check failed: " + message, null);
                if (!silent) {
                    AlertDialog dialog = new AlertDialog.Builder(MainActivity.this, R.style.GlassDialogTheme)
                            .setTitle(getString(R.string.setting_app_update, BuildConfig.VERSION_NAME))
                            .setMessage(getString(R.string.app_update_error, message))
                            .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                            .setNegativeButton(R.string.close, null)
                            .create();
                    dialog.setOnDismissListener(d -> scheduleAutoHide());
                    dialog.show();
                }
            }
        });
    }

    private void showUpdateAvailableDialog(@NonNull AppUpdater.UpdateInfo info) {
        mainHandler.removeCallbacks(autoHideRunnable);
        String notes = info.changelog.isEmpty() ? "" : "\n\n" + info.changelog;
        String body = getString(
                R.string.app_update_available_body,
                BuildConfig.VERSION_NAME,
                info.versionName,
                notes);
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
                .setTitle(getString(R.string.app_update_available_title, info.versionName))
                .setMessage(body)
                .setPositiveButton(R.string.app_update_download_install, (d, w) -> startApkDownload(info))
                .setNeutralButton(R.string.app_update_change_url, (d, w) -> showSetUpdateUrlDialog(true))
                .setNegativeButton(R.string.app_update_later, null)
                .create();
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void startApkDownload(@NonNull AppUpdater.UpdateInfo info) {
        mainHandler.removeCallbacks(autoHideRunnable);
        int pad = dp(16);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        TextView progressText = new TextView(this);
        progressText.setTextColor(Color.parseColor("#E0EEFF"));
        progressText.setTextSize(13f);
        progressText.setText(getString(R.string.app_update_downloading_unknown, 0.0f));
        container.addView(progressText);

        ProgressBar progressBar = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = dp(10);
        container.addView(progressBar, barParams);

        AlertDialog progressDialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
                .setTitle(getString(R.string.app_update_downloading_title, info.versionName))
                .setView(container)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (d, w) -> appUpdater.cancelDownload())
                .create();
        progressDialog.setOnDismissListener(d -> scheduleAutoHide());
        progressDialog.show();

        appUpdater.downloadApk(this, info.apkUrl, new AppUpdater.DownloadCallback() {
            @Override
            public void onProgress(long downloadedBytes, long totalBytes) {
                if (isFinishing() || !progressDialog.isShowing()) {
                    return;
                }
                float dlMb = downloadedBytes / (1024f * 1024f);
                if (totalBytes > 0) {
                    int pct = (int) Math.min(100, (downloadedBytes * 100L) / totalBytes);
                    float totalMb = totalBytes / (1024f * 1024f);
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress(pct);
                    progressText.setText(getString(
                            R.string.app_update_downloading_progress, pct, dlMb, totalMb));
                } else {
                    progressBar.setIndeterminate(true);
                    progressText.setText(getString(R.string.app_update_downloading_unknown, dlMb));
                }
            }

            @Override
            public void onSuccess(@NonNull File apkFile) {
                if (isFinishing()) {
                    return;
                }
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                boolean launched = AppUpdater.installApk(MainActivity.this, apkFile);
                if (!launched) {
                    pendingInstallApk = apkFile;
                    Toast.makeText(
                            MainActivity.this,
                            R.string.app_update_grant_install,
                            Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (isFinishing()) {
                    return;
                }
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                ErrorLogger.logError(MainActivity.this, "UPDATE", "Download failed: " + message, null);
                Toast.makeText(
                        MainActivity.this,
                        getString(R.string.app_update_download_failed, message),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showErrorLogDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        int pad = dp(14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, 0);

        ScrollView scrollView = new ScrollView(this);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220));
        TextView logText = new TextView(this);
        String logs = ErrorLogger.readLogs(this);
        logText.setText(logs.trim().isEmpty() ? getString(R.string.error_log_empty) : logs);
        logText.setTextColor(Color.parseColor("#D8E6F5"));
        logText.setTextSize(11f);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setTextIsSelectable(true);
        scrollView.addView(logText);
        root.addView(scrollView, scrollParams);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(10);

        Button saveBtn = new Button(this);
        saveBtn.setText(R.string.error_log_save);
        saveBtn.setBackgroundResource(R.drawable.bg_button_tv);
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setAllCaps(false);

        Button copyBtn = new Button(this);
        copyBtn.setText(R.string.error_log_copy);
        copyBtn.setBackgroundResource(R.drawable.bg_button_tv);
        copyBtn.setTextColor(Color.WHITE);
        copyBtn.setAllCaps(false);

        Button clearBtn = new Button(this);
        clearBtn.setText(R.string.error_log_clear);
        clearBtn.setBackgroundResource(R.drawable.bg_button_tv);
        clearBtn.setTextColor(Color.parseColor("#FF8A80"));
        clearBtn.setAllCaps(false);

        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(
                0, dp(36), 1f);
        LinearLayout.LayoutParams midBtnParams = new LinearLayout.LayoutParams(
                0, dp(36), 1f);
        midBtnParams.leftMargin = dp(6);
        actionRow.addView(saveBtn, btnParams);
        actionRow.addView(copyBtn, midBtnParams);
        actionRow.addView(clearBtn, midBtnParams);
        root.addView(actionRow, rowParams);

        saveBtn.setOnClickListener(v -> {
            String path = ErrorLogger.exportLogs(this);
            if (path != null) {
                Toast.makeText(this, getString(R.string.error_log_saved, path), Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, R.string.error_log_save_failed, Toast.LENGTH_SHORT).show();
            }
        });
        copyBtn.setOnClickListener(v -> {
            String current = ErrorLogger.readLogs(this);
            if (current.trim().isEmpty()) {
                Toast.makeText(this, R.string.error_log_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("TV4 IPTV Error Log", current));
                Toast.makeText(this, R.string.error_log_copied, Toast.LENGTH_SHORT).show();
            }
        });
        clearBtn.setOnClickListener(v -> {
            ErrorLogger.clearLogs(this);
            logText.setText(R.string.error_log_empty);
            Toast.makeText(this, R.string.error_log_cleared, Toast.LENGTH_SHORT).show();
        });

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
                .setTitle(R.string.error_log_dialog_title)
                .setView(root)
                .setNegativeButton(R.string.close, null)
                .create();
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void showPlayDirectLinkDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        int pad = dp(16);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText streamInput = new EditText(this);
        streamInput.setHint(R.string.play_link_hint);
        streamInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        streamInput.setSingleLine(true);
        container.addView(streamInput);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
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
                    streamInput.setError(getString(R.string.invalid_stream_url));
                    streamInput.requestFocus();
                    return;
                }
                hideKeyboard(streamInput);
                dialog.dismiss();
                playChannel(new Channel(0, getString(R.string.direct_channel), "", streamUrl, null, null));
            });
            streamInput.requestFocus();
        });
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void playChannel(@NonNull Channel channel) {
        if (player == null) {
            return;
        }
        mainHandler.removeCallbacks(retryRunnable);
        retryCount = 0;
        videoWidth = 0;
        videoHeight = 0;
        currentChannel = channel;
        focusedChannel = channel;

        if (channel.number > 0) {
            prefs.saveLastChannelUrl(channel.url);
        }

        emptyVideoHint.setVisibility(View.GONE);
        videoContainer.setBackgroundColor(Color.BLACK);
        bufferingIndicator.setVisibility(View.VISIBLE);

        String connectingMsg = getString(R.string.status_connecting, channel.name);
        statusText.setText(connectingMsg);
        updateOsd(connectingMsg);

        channelAdapter.updateFavoritesAndActive(prefs.getFavoriteUrls(), channel.url);

        pendingMimeCandidates.clear();
        pendingMimeCandidates.addAll(
                StreamMimeHelper.buildMimeCandidates(channel.url, channel.manifestType));
        mimeCandidateIndex = 0;
        prepareCurrentCandidate();

        scheduleAutoHide();
    }

    private void retryCurrentChannel() {
        if (player == null || currentChannel == null) {
            return;
        }
        bufferingIndicator.setVisibility(View.VISIBLE);
        prepareCurrentCandidate();
    }

    private void prepareCurrentCandidate() {
        if (player == null || currentChannel == null || pendingMimeCandidates.isEmpty()) {
            return;
        }
        int index = Math.min(mimeCandidateIndex, pendingMimeCandidates.size() - 1);
        String mimeType = pendingMimeCandidates.get(index);
        DefaultHttpDataSource.Factory httpFactory = createHttpDataSourceFactory(currentChannel);
        DataSource.Factory dataSourceFactory = httpFactory;
        boolean useSoftwareClearKey = false;
        if ("clearkey".equals(currentChannel.drmScheme) && currentChannel.drmLicenseKey != null) {
            Map<String, byte[]> keyMap = ClearKeyHelper.parseHexKeyMap(currentChannel.drmLicenseKey);
            if (!keyMap.isEmpty()) {
                dataSourceFactory = new CencDecryptingDataSource.Factory(httpFactory, keyMap);
                useSoftwareClearKey = true;
            }
        }
        DefaultMediaSourceFactory mediaSourceFactory = new DefaultMediaSourceFactory(this)
                .setDataSourceFactory(dataSourceFactory);
        if (!useSoftwareClearKey) {
            attachDrmIfNeeded(mediaSourceFactory, httpFactory, currentChannel);
        }
        MediaItem.Builder itemBuilder = new MediaItem.Builder()
                .setUri(Uri.parse(currentChannel.url));
        if (!mimeType.isEmpty()) {
            itemBuilder.setMimeType(mimeType);
        }

        player.stop();
        player.setMediaSource(mediaSourceFactory.createMediaSource(itemBuilder.build()));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void attachDrmIfNeeded(
            @NonNull DefaultMediaSourceFactory mediaSourceFactory,
            @NonNull DefaultHttpDataSource.Factory httpFactory,
            @NonNull Channel channel) {
        if (!"clearkey".equals(channel.drmScheme) || channel.drmLicenseKey == null) {
            return;
        }
        MediaDrmCallback callback;
        if (ClearKeyHelper.isHttpLicenseUrl(channel.drmLicenseKey)) {
            callback = new HttpMediaDrmCallback(channel.drmLicenseKey, httpFactory);
        } else {
            String jwkJson = ClearKeyHelper.buildClearKeyJwkJson(channel.drmLicenseKey);
            if (jwkJson == null) {
                return;
            }
            callback = new LocalMediaDrmCallback(jwkJson.getBytes(StandardCharsets.UTF_8));
        }
        DefaultDrmSessionManager drmSessionManager = new DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(callback);
        mediaSourceFactory.setDrmSessionManagerProvider(unused -> drmSessionManager);
    }

    private boolean isFormatError(@NonNull PlaybackException error) {
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                || error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
                || error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED) {
            return true;
        }
        Throwable cause = error.getCause();
        while (cause != null) {
            if (cause instanceof UnrecognizedInputFormatException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private int extractHttpErrorCode(@NonNull PlaybackException error) {
        Throwable cause = error.getCause();
        while (cause != null) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                return ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
            }
            cause = cause.getCause();
        }
        return -1;
    }

    @NonNull
    private DefaultHttpDataSource.Factory createHttpDataSourceFactory(@NonNull Channel channel) {
        String ua = channel.userAgent != null ? channel.userAgent : DEFAULT_USER_AGENT;
        DefaultHttpDataSource.Factory factory = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(20_000)
                .setUserAgent(ua);
        Map<String, String> headers = new HashMap<>();
        if (channel.referrer != null && !channel.referrer.isEmpty()) {
            headers.put("Referer", channel.referrer);
        }
        if (channel.origin != null && !channel.origin.isEmpty()) {
            headers.put("Origin", channel.origin);
        }
        if (!headers.isEmpty()) {
            factory.setDefaultRequestProperties(headers);
        }
        return factory;
    }

    private void rebuildGroupsAndFilter() {
        Set<String> favs = prefs.getFavoriteUrls();
        Map<String, Integer> groupCounts = new LinkedHashMap<>();
        int favCount = 0;

        for (Channel ch : allChannels) {
            if (favs.contains(ch.url)) {
                favCount++;
            }
            if (!ch.group.isEmpty()) {
                Integer current = groupCounts.get(ch.group);
                groupCounts.put(ch.group, current == null ? 1 : current + 1);
            }
        }

        List<GroupAdapter.GroupItem> groups = new ArrayList<>();
        groups.add(new GroupAdapter.GroupItem(
                GROUP_ALL,
                getString(R.string.group_all) + " (" + allChannels.size() + ")"));
        if (favCount > 0 || GROUP_FAVORITES.equals(selectedGroupId)) {
            groups.add(new GroupAdapter.GroupItem(
                    GROUP_FAVORITES,
                    getString(R.string.group_favorites) + " (" + favCount + ")"));
        }
        for (Map.Entry<String, Integer> entry : groupCounts.entrySet()) {
            groups.add(new GroupAdapter.GroupItem(
                    entry.getKey(),
                    entry.getKey() + " (" + entry.getValue() + ")"));
        }

        boolean foundSelected = false;
        for (GroupAdapter.GroupItem item : groups) {
            if (item.id.equals(selectedGroupId)) {
                foundSelected = true;
                break;
            }
        }
        if (!foundSelected) {
            selectedGroupId = GROUP_ALL;
        }

        groupAdapter.submitGroups(groups, selectedGroupId);
        applyFilter();
    }

    private void applyFilter() {
        Set<String> favs = prefs.getFavoriteUrls();
        String query = searchInput.getText().toString().trim().toLowerCase(Locale.getDefault());
        filteredChannels.clear();

        for (Channel ch : allChannels) {
            if (GROUP_FAVORITES.equals(selectedGroupId) && !favs.contains(ch.url)) {
                continue;
            }
            if (!GROUP_ALL.equals(selectedGroupId)
                    && !GROUP_FAVORITES.equals(selectedGroupId)
                    && !selectedGroupId.equals(ch.group)) {
                continue;
            }
            if (!query.isEmpty()) {
                String lowerName = ch.name.toLowerCase(Locale.getDefault());
                String lowerGroup = ch.group.toLowerCase(Locale.getDefault());
                if (!lowerName.contains(query) && !lowerGroup.contains(query)) {
                    continue;
                }
            }
            filteredChannels.add(ch);
        }

        String activeUrl = currentChannel != null ? currentChannel.url : null;
        channelAdapter.submitData(filteredChannels, favs, activeUrl);

        if (!allChannels.isEmpty()) {
            statusText.setText(getString(
                    R.string.status_playlist_loaded,
                    allChannels.size(),
                    filteredChannels.size()));
        }
    }

    private void toggleFavoriteFor(@NonNull Channel channel) {
        boolean added = prefs.toggleFavorite(channel.url);
        Toast.makeText(
                this,
                getString(added ? R.string.favorite_added : R.string.favorite_removed, channel.name),
                Toast.LENGTH_SHORT).show();
        rebuildGroupsAndFilter();
    }

    private void showSourcesDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        List<AppPrefs.IptvSource> sources = prefs.getSources();
        if (sources.isEmpty()) {
            Toast.makeText(this, R.string.recent_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            AppPrefs.IptvSource src = sources.get(i);
            labels[i] = src.name + "\n" + src.url;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
                .setTitle(R.string.recent_dialog_title)
                .setItems(labels, (dialog, which) -> {
                    AppPrefs.IptvSource chosen = sources.get(which);
                    loadPlaylistInternal(chosen.url, true, false);
                })
                .setNeutralButton(R.string.add_source, (dialog, which) -> showAddSourceDialog())
                .setNegativeButton(R.string.cancel, null);
        if (sources.size() > 1) {
            builder.setPositiveButton(R.string.remove_source, (dialog, which) -> showRemoveSourceDialog());
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void showRemoveSourceDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        List<AppPrefs.IptvSource> sources = prefs.getSources();
        if (sources.isEmpty()) {
            return;
        }
        String[] labels = new String[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            AppPrefs.IptvSource src = sources.get(i);
            labels[i] = src.name + "\n" + src.url;
        }
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
                .setTitle(R.string.remove_source_title)
                .setItems(labels, (d, which) -> {
                    AppPrefs.IptvSource target = sources.get(which);
                    prefs.removeSource(target.url);
                    Toast.makeText(
                            this,
                            getString(R.string.source_removed, target.name),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void showAddSourceDialog() {
        mainHandler.removeCallbacks(autoHideRunnable);
        int pad = (int) (16 * getResources().getDisplayMetrics().density + 0.5f);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText nameInput = new EditText(this);
        nameInput.setHint(R.string.source_name_hint);
        nameInput.setSingleLine(true);
        container.addView(nameInput);

        EditText linkInput = new EditText(this);
        linkInput.setHint(R.string.source_url_hint);
        linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        linkInput.setSingleLine(true);
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        linkParams.topMargin = pad / 2;
        container.addView(linkInput, linkParams);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.GlassDialogTheme)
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
                    linkInput.setError(getString(R.string.invalid_playlist_url));
                    linkInput.requestFocus();
                    return;
                }
                String sourceName = nameInput.getText().toString().trim();
                hideKeyboard(linkInput);
                prefs.saveSource(sourceName, sourceUrl);
                dialog.dismiss();
                loadPlaylistInternal(sourceUrl, true, false);
            });
            linkInput.requestFocus();
        });
        dialog.setOnDismissListener(d -> scheduleAutoHide());
        dialog.show();
    }

    private void showChrome(boolean focusActiveChannel) {
        mainHandler.removeCallbacks(autoHideRunnable);
        isChromeVisible = true;
        chromeOverlay.setVisibility(View.VISIBLE);
        updateOsdMargins(true);

        if (focusActiveChannel && !filteredChannels.isEmpty()) {
            int pos = currentChannel != null
                    ? channelAdapter.findPositionByUrl(currentChannel.url)
                    : 0;
            int target = pos >= 0 ? pos : 0;
            channelList.scrollToPosition(target);
            channelList.post(() -> {
                RecyclerView.ViewHolder vh = channelList.findViewHolderForAdapterPosition(target);
                if (vh != null) {
                    vh.itemView.requestFocus();
                } else {
                    channelList.requestFocus();
                }
            });
        }
        scheduleAutoHide();
    }

    private void hideChrome() {
        if (currentChannel == null) {
            return;
        }
        mainHandler.removeCallbacks(autoHideRunnable);
        hideKeyboard(searchInput);
        isChromeVisible = false;
        chromeOverlay.setVisibility(View.GONE);
        updateOsdMargins(false);
        videoContainer.requestFocus();
    }

    private void updateOsdMargins(boolean sidebarOpen) {
        ViewGroup.LayoutParams raw = channelOsd.getLayoutParams();
        if (raw instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
            lp.leftMargin = dp(sidebarOpen ? 290 : 20);
            channelOsd.setLayoutParams(lp);
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void scheduleAutoHide() {
        mainHandler.removeCallbacks(autoHideRunnable);
        if (isChromeVisible && currentChannel != null && !isTextInputFocused()) {
            mainHandler.postDelayed(autoHideRunnable, AUTO_HIDE_DELAY_MS);
        }
    }

    private void resetAutoHideTimer() {
        if (!isChromeVisible) {
            return;
        }
        if (isTextInputFocused()) {
            mainHandler.removeCallbacks(autoHideRunnable);
        } else {
            scheduleAutoHide();
        }
    }

    private boolean isTextInputFocused() {
        return getCurrentFocus() == searchInput;
    }

    private void updateOsd(@NonNull String stateText) {
        if (currentChannel == null) {
            return;
        }
        String prefix = currentChannel.number > 0
                ? String.format(Locale.US, "%03d  •  ", currentChannel.number)
                : "";
        osdChannelTitle.setText(prefix + currentChannel.name);
        osdChannelMeta.setText(buildOsdMeta(currentChannel, stateText));
        channelOsd.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(osdHideRunnable);
        mainHandler.postDelayed(osdHideRunnable, OSD_HIDE_DELAY_MS);
    }

    @NonNull
    private String buildPlayingStatus(@NonNull Channel channel) {
        String base = getString(R.string.status_playing, channel.name);
        if (videoWidth > 0 && videoHeight > 0) {
            return base + "  •  " + videoWidth + "×" + videoHeight;
        }
        return base;
    }

    @NonNull
    private String buildOsdMeta(@NonNull Channel channel, @NonNull String stateText) {
        if (!channel.group.isEmpty()) {
            return channel.group + "  •  " + stateText;
        }
        return stateText;
    }

    private void zapChannel(int delta) {
        List<Channel> list = channelAdapter.getItems();
        if (list.isEmpty()) {
            return;
        }
        int currentIndex = currentChannel != null
                ? channelAdapter.findPositionByUrl(currentChannel.url)
                : -1;
        int nextIndex;
        if (currentIndex < 0) {
            nextIndex = 0;
        } else {
            nextIndex = (currentIndex + delta + list.size()) % list.size();
        }
        playChannel(list.get(nextIndex));
    }

    private void togglePlayPause() {
        if (player == null || currentChannel == null) {
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            String msg = getString(R.string.status_paused, currentChannel.name);
            statusText.setText(msg);
            updateOsd(msg);
        } else {
            player.play();
            String msg = buildPlayingStatus(currentChannel);
            statusText.setText(msg);
            updateOsd(msg);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        resetAutoHideTimer();
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            resetAutoHideTimer();
            int keyCode = event.getKeyCode();

            if (!isChromeVisible) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_CHANNEL_DOWN:
                        zapChannel(-1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_CHANNEL_UP:
                        zapChannel(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_MENU:
                        showChrome(true);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_INFO:
                        if (currentChannel != null) {
                            updateOsd(buildPlayingStatus(currentChannel));
                        }
                        return true;
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    case KeyEvent.KEYCODE_SPACE:
                        togglePlayPause();
                        return true;
                    case KeyEvent.KEYCODE_BACK:
                        showChrome(true);
                        return true;
                }
            } else {
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                        && currentChannel != null
                        && isDescendantOf(getCurrentFocus(), channelList)) {
                    hideChrome();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    togglePlayPause();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (isTextInputFocused()) {
                        channelList.requestFocus();
                        return true;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastBackPressMs < 2500L) {
                        finish();
                    } else {
                        lastBackPressMs = now;
                        Toast.makeText(this, R.string.press_back_again, Toast.LENGTH_SHORT).show();
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean isDescendantOf(@Nullable View view, @NonNull View parent) {
        View cur = view;
        while (cur != null) {
            if (cur == parent) {
                return true;
            }
            if (cur.getParent() instanceof View) {
                cur = (View) cur.getParent();
            } else {
                break;
            }
        }
        return false;
    }

    private void hideKeyboard(@NonNull View view) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private boolean isHttpUrl(@NonNull String value) {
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

    private boolean isValidStreamUrl(@NonNull String value) {
        if (value.isEmpty()) {
            return false;
        }
        String lower = value.toLowerCase(Locale.US);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingInstallApk != null && pendingInstallApk.exists()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            AppUpdater.installApk(this, apk);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player != null && player.isPlaying()) {
            player.pause();
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        playlistRepository.shutdown();
        if (appUpdater != null) {
            appUpdater.shutdown();
        }
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}
