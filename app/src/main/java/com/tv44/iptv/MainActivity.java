package com.tv44.iptv;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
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
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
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

import com.tv44.iptv.epg.EpgRepository;
import com.tv44.iptv.logging.ErrorLogger;
import com.tv44.iptv.model.Channel;
import com.tv44.iptv.network.HttpClients;
import com.tv44.iptv.network.PlaylistRepository;
import com.tv44.iptv.parser.M3uParser;
import com.tv44.iptv.player.CencDecryptingDataSource;
import com.tv44.iptv.player.ClearKeyHelper;
import com.tv44.iptv.player.OkHttpStreamDataSource;
import com.tv44.iptv.player.StreamMimeHelper;
import com.tv44.iptv.storage.AppPrefs;
import com.tv44.iptv.ui.ChannelAdapter;
import com.tv44.iptv.ui.ChannelLogoLoader;
import com.tv44.iptv.ui.GroupAdapter;
import com.tv44.iptv.ui.SettingsController;
import com.tv44.iptv.update.AppUpdater;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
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
    private static final long OSD_HIDE_DELAY_MS = 4500L;
    private static final long CLOCK_TICK_MS = 30_000L;
    private static final int MAX_RETRIES = 3;

    private final List<Channel> allChannels = new ArrayList<>();
    private final List<Channel> filteredChannels = new ArrayList<>();
    private final List<String> pendingMimeCandidates = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private AppPrefs prefs;
    private PlaylistRepository playlistRepository;
    private EpgRepository epgRepository;
    private ChannelLogoLoader logoLoader;
    private AppUpdater appUpdater;
    private SettingsController settingsController;

    @Nullable
    private File pendingInstallApk;

    private View chromeOverlay;
    private View videoContainer;
    private PlayerView playerView;
    private TextView emptyVideoHint;
    private ProgressBar bufferingIndicator;
    private View channelOsd;
    private ImageView osdChannelLogo;
    private TextView osdChannelTitle;
    private TextView osdChannelMeta;
    private TextView osdClock;
    private View osdEpgBox;
    private TextView osdEpgNow;
    private ProgressBar osdEpgProgress;
    private TextView osdEpgNext;

    private TextView sourceBadge;
    private TextView topClock;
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
    @Nullable
    private String currentEpgUrl;

    private String selectedGroupId = GROUP_ALL;
    private boolean isChromeVisible = true;
    private boolean hasAutoPlayedOnLaunch = false;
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
    private final Runnable clockRunnable = new Runnable() {
        @Override
        public void run() {
            updateClockViews();
            mainHandler.postDelayed(this, CLOCK_TICK_MS);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = new AppPrefs(this);
        playlistRepository = new PlaylistRepository(this);
        epgRepository = new EpgRepository(this);
        logoLoader = new ChannelLogoLoader(this);
        appUpdater = new AppUpdater();
        settingsController = new SettingsController(this, prefs, appUpdater, createSettingsHost());

        bindViews();
        setupLists();
        setupActions();
        initPlayer();
        updateClockViews();
        mainHandler.postDelayed(clockRunnable, CLOCK_TICK_MS);

        String savedUrl = prefs.getPlaylistUrl();
        if (!savedUrl.isEmpty()) {
            loadPlaylistInternal(savedUrl, false, false, true);
        } else {
            channelList.requestFocus();
        }
        if (SettingsController.isHttpUrl(prefs.getUpdateUrl())) {
            settingsController.checkForAppUpdate(true);
        }
    }

    private SettingsController.Host createSettingsHost() {
        return new SettingsController.Host() {
            @Override
            public void onPauseAutoHide() {
                mainHandler.removeCallbacks(autoHideRunnable);
            }

            @Override
            public void onResumeAutoHide() {
                scheduleAutoHide();
            }

            @Override
            public void onLoadSourceRequested(@NonNull String url) {
                searchInput.setText("");
                loadPlaylistInternal(url, true, false, false);
            }

            @Override
            public void onRefreshPlaylistRequested() {
                refreshCurrentPlaylist();
            }

            @Override
            public void onPlayDirectLinkRequested(@NonNull String url) {
                playChannel(new Channel(0, getString(R.string.direct_channel), "", url, null, null));
            }

            @Override
            public void onDisplayOptionsChanged() {
                channelAdapter.setDisplayOptions(prefs.isShowChannelLogos(), prefs.isEpgEnabled());
                if (prefs.isEpgEnabled() && currentEpgUrl != null && !allChannels.isEmpty()) {
                    loadEpgIfAvailable(currentEpgUrl);
                } else if (!prefs.isEpgEnabled()) {
                    epgRepository.clear();
                    channelAdapter.notifyEpgChanged();
                }
            }

            @Override
            public void onMaxVideoQualityChanged(int maxHeight) {
                applyVideoQualityLimit(maxHeight);
            }

            @Override
            public void onPendingInstallApk(@NonNull File apkFile) {
                pendingInstallApk = apkFile;
            }
        };
    }

    private void bindViews() {
        chromeOverlay = findViewById(R.id.chromeOverlay);
        videoContainer = findViewById(R.id.videoContainer);
        playerView = findViewById(R.id.playerView);
        emptyVideoHint = findViewById(R.id.emptyVideoHint);
        bufferingIndicator = findViewById(R.id.bufferingIndicator);
        channelOsd = findViewById(R.id.channelOsd);
        osdChannelLogo = findViewById(R.id.osdChannelLogo);
        osdChannelTitle = findViewById(R.id.osdChannelTitle);
        osdChannelMeta = findViewById(R.id.osdChannelMeta);
        osdClock = findViewById(R.id.osdClock);
        osdEpgBox = findViewById(R.id.osdEpgBox);
        osdEpgNow = findViewById(R.id.osdEpgNow);
        osdEpgProgress = findViewById(R.id.osdEpgProgress);
        osdEpgNext = findViewById(R.id.osdEpgNext);

        TextView appTitle = findViewById(R.id.appTitle);
        appTitle.setText(getString(
                R.string.app_title_version,
                getString(R.string.app_name),
                BuildConfig.VERSION_NAME));
        sourceBadge = findViewById(R.id.sourceBadge);
        topClock = findViewById(R.id.topClock);
        updateSourceBadge();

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
        }, logoLoader, epgRepository);
        channelAdapter.setDisplayOptions(prefs.isShowChannelLogos(), prefs.isEpgEnabled());
        channelList.setLayoutManager(new LinearLayoutManager(this));
        channelList.setAdapter(channelAdapter);
    }

    private void setupActions() {
        Button updateButton = findViewById(R.id.updateButton);
        Button settingsButton = findViewById(R.id.settingsButton);
        Button fullscreenButton = findViewById(R.id.fullscreenButton);
        Button favoriteToggleButton = findViewById(R.id.favoriteToggleButton);

        updateButton.setOnClickListener(v -> refreshCurrentPlaylist());
        settingsButton.setOnClickListener(v -> settingsController.showSettingsDialog());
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
        applyVideoQualityLimit(prefs.getMaxVideoHeight());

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

    private void applyVideoQualityLimit(int maxHeight) {
        if (player == null) {
            return;
        }
        TrackSelectionParameters.Builder builder = player.getTrackSelectionParameters().buildUpon();
        if (maxHeight > 0) {
            int maxWidth = (maxHeight * 16) / 9 + 64;
            builder.setMaxVideoSize(maxWidth, maxHeight);
        } else {
            builder.clearVideoSizeConstraints();
        }
        player.setTrackSelectionParameters(builder.build());
    }

    private void refreshCurrentPlaylist() {
        String targetUrl = prefs.getPlaylistUrl();
        if (!SettingsController.isHttpUrl(targetUrl)) {
            statusText.setText(R.string.invalid_playlist_url);
            return;
        }
        loadPlaylistInternal(targetUrl, true, true, false);
    }

    private void loadPlaylistInternal(
            @NonNull String playlistUrl,
            boolean userInitiated,
            boolean isRefresh,
            boolean allowCacheFirst) {
        if (!allowCacheFirst || allChannels.isEmpty()) {
            statusText.setText(isRefresh ? R.string.updating_playlist : R.string.loading_playlist);
        }
        playlistRepository.loadPlaylist(playlistUrl, allowCacheFirst, new PlaylistRepository.Callback() {
            @Override
            public void onSuccess(
                    @NonNull String url,
                    @NonNull M3uParser.ParsedPlaylist playlist,
                    boolean fromCache) {
                if (isFinishing()) {
                    return;
                }
                boolean wasEmpty = allChannels.isEmpty();
                allChannels.clear();
                allChannels.addAll(playlist.channels);
                currentEpgUrl = playlist.epgUrl;
                prefs.savePlaylistUrl(url);
                updateSourceBadge();
                if (wasEmpty || userInitiated) {
                    selectedGroupId = GROUP_ALL;
                }
                rebuildGroupsAndFilter();

                if (isRefresh && !fromCache) {
                    Toast.makeText(
                            MainActivity.this,
                            getString(R.string.updated_playlist_toast, playlist.channels.size()),
                            Toast.LENGTH_SHORT).show();
                }

                if (prefs.isEpgEnabled() && playlist.epgUrl != null && !fromCache) {
                    loadEpgIfAvailable(playlist.epgUrl);
                } else if (prefs.isEpgEnabled() && playlist.epgUrl != null && fromCache && wasEmpty) {
                    loadEpgIfAvailable(playlist.epgUrl);
                }

                String lastChannelUrl = prefs.getLastChannelUrl();
                int targetPos = channelAdapter.findPositionByUrl(lastChannelUrl);
                if (targetPos < 0 && !filteredChannels.isEmpty()) {
                    targetPos = 0;
                }
                if (targetPos >= 0 && (wasEmpty || userInitiated)) {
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

                // Auto-play last watched channel once on app launch if enabled
                if (!userInitiated && !hasAutoPlayedOnLaunch && currentChannel == null
                        && prefs.isAutoPlayLastChannel() && !lastChannelUrl.isEmpty()) {
                    Channel lastMatch = findChannelByUrl(allChannels, lastChannelUrl);
                    if (lastMatch != null) {
                        hasAutoPlayedOnLaunch = true;
                        playChannel(lastMatch);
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

    private void loadEpgIfAvailable(@NonNull String epgUrl) {
        Set<String> neededIds = new HashSet<>();
        for (Channel ch : allChannels) {
            if (ch.tvgId != null && !ch.tvgId.isEmpty()) {
                neededIds.add(ch.tvgId.toLowerCase(Locale.US));
            }
        }
        if (neededIds.isEmpty()) {
            return;
        }
        epgRepository.loadEpg(epgUrl, neededIds, count -> {
            if (isFinishing()) {
                return;
            }
            channelAdapter.notifyEpgChanged();
            if (currentChannel != null && channelOsd.getVisibility() == View.VISIBLE) {
                updateOsdEpg(currentChannel);
            }
        });
    }

    @Nullable
    private static Channel findChannelByUrl(@NonNull List<Channel> list, @NonNull String url) {
        for (Channel ch : list) {
            if (url.equals(ch.url)) {
                return ch;
            }
        }
        return null;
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

        channelAdapter.updateActiveChannel(prefs.getFavoriteUrls(), channel.url);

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
        HttpDataSource.Factory httpFactory = createHttpDataSourceFactory(currentChannel);
        DataSource.Factory dataSourceFactory = httpFactory;
        boolean useSoftwareClearKey = false;
        if ("clearkey".equals(currentChannel.drmScheme) && currentChannel.drmLicenseKey != null) {
            if (ClearKeyHelper.isHttpLicenseUrl(currentChannel.drmLicenseKey)) {
                dataSourceFactory = new CencDecryptingDataSource.Factory(
                        this, httpFactory, Collections.emptyMap(), currentChannel.drmLicenseKey);
                useSoftwareClearKey = true;
            } else {
                Map<String, byte[]> keyMap = ClearKeyHelper.parseAnyLocalKeyMap(currentChannel.drmLicenseKey);
                if (!keyMap.isEmpty()) {
                    dataSourceFactory = new CencDecryptingDataSource.Factory(
                            this, httpFactory, keyMap, null);
                    useSoftwareClearKey = true;
                }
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
            @NonNull HttpDataSource.Factory httpFactory,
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
    private HttpDataSource.Factory createHttpDataSourceFactory(@NonNull Channel channel) {
        String ua = channel.userAgent != null ? channel.userAgent : DEFAULT_USER_AGENT;
        OkHttpStreamDataSource.Factory factory = new OkHttpStreamDataSource.Factory(HttpClients.getSharedClient())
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
            lp.setMarginStart(dp(sidebarOpen ? 296 : 20));
            channelOsd.setLayoutParams(lp);
        }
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

    private void updateSourceBadge() {
        if (sourceBadge != null && prefs != null) {
            sourceBadge.setText(prefs.getActiveSourceName());
        }
    }

    private void updateClockViews() {
        String timeStr = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        if (topClock != null) {
            topClock.setText(timeStr);
        }
        if (osdClock != null) {
            osdClock.setText(timeStr);
        }
    }

    private void updateOsd(@NonNull String stateText) {
        if (currentChannel == null) {
            return;
        }
        updateClockViews();
        if (prefs.isShowChannelLogos()) {
            logoLoader.load(currentChannel.logoUrl, osdChannelLogo);
        } else {
            osdChannelLogo.setVisibility(View.GONE);
        }
        String title = currentChannel.number > 0
                ? getString(R.string.osd_title_numbered, currentChannel.number, currentChannel.name)
                : currentChannel.name;
        osdChannelTitle.setText(title);
        osdChannelMeta.setText(buildOsdMeta(currentChannel, stateText));
        updateOsdEpg(currentChannel);

        channelOsd.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(osdHideRunnable);
        mainHandler.postDelayed(osdHideRunnable, OSD_HIDE_DELAY_MS);
    }

    private void updateOsdEpg(@NonNull Channel channel) {
        if (!prefs.isEpgEnabled() || channel.tvgId == null) {
            osdEpgBox.setVisibility(View.GONE);
            return;
        }
        long nowMs = System.currentTimeMillis();
        EpgRepository.NowNext nn = epgRepository.getNowAndNext(channel.tvgId, nowMs);
        if (nn == null || (nn.current == null && nn.next == null)) {
            osdEpgBox.setVisibility(View.GONE);
            return;
        }
        osdEpgBox.setVisibility(View.VISIBLE);
        if (nn.current != null) {
            String range = EpgRepository.formatTimeRange(nn.current.startMs, nn.current.stopMs);
            osdEpgNow.setText(getString(R.string.epg_now, range, nn.current.title));
            osdEpgNow.setVisibility(View.VISIBLE);
            osdEpgProgress.setProgress(nn.getProgressPercent(nowMs));
            osdEpgProgress.setVisibility(View.VISIBLE);
        } else {
            osdEpgNow.setVisibility(View.GONE);
            osdEpgProgress.setVisibility(View.GONE);
        }
        if (nn.next != null) {
            String nextRange = EpgRepository.formatTimeRange(nn.next.startMs, nn.next.stopMs);
            osdEpgNext.setText(getString(R.string.epg_next, nextRange, nn.next.title));
            osdEpgNext.setVisibility(View.VISIBLE);
        } else {
            osdEpgNext.setVisibility(View.GONE);
        }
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
        int nextIndex = currentIndex < 0 ? 0 : (currentIndex + delta + list.size()) % list.size();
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

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateClockViews();
        if (pendingInstallApk != null && pendingInstallApk.exists()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                    || getPackageManager().canRequestPackageInstalls()) {
                AppUpdater.installApk(this, apk);
            }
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
        settingsController.shutdown();
        playlistRepository.shutdown();
        epgRepository.shutdown();
        logoLoader.shutdown();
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
