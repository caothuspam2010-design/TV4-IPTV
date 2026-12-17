package com.tv44.iptv.player;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import com.tv44.iptv.logging.ErrorLogger;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Media3 DataSource wrapper that buffers DASH MPD manifests and fMP4 segments (init/media),
 * strips ContentProtection tags from MPD XML, lazily fetches remote ClearKey JWK JSON with retry
 * on transient failures, and decrypts CENC AES-128-CTR segments in software.
 */
@UnstableApi
public final class CencDecryptingDataSource implements DataSource {
    private static final int MAX_BUFFER_BYTES = 8 * 1024 * 1024;
    private static final int MAX_LICENSE_BYTES = 64 * 1024;
    private static final int MAX_LICENSE_ATTEMPTS = 3;

    public static final class Factory implements DataSource.Factory {
        @Nullable
        private final Context appContext;
        private final DataSource.Factory upstreamFactory;
        private final CencMp4Decryptor.CencState sharedState;
        @Nullable
        private final String remoteLicenseUrl;
        private final Object licenseLock = new Object();
        private volatile boolean remoteLicenseLoaded;
        private int licenseAttempts = 0;

        public Factory(
                @Nullable Context context,
                @NonNull DataSource.Factory upstreamFactory,
                @NonNull Map<String, byte[]> kidToKey,
                @Nullable String remoteLicenseUrl) {
            this.appContext = context != null ? context.getApplicationContext() : null;
            this.upstreamFactory = upstreamFactory;
            this.sharedState = new CencMp4Decryptor.CencState(kidToKey);
            this.remoteLicenseUrl = remoteLicenseUrl;
            this.remoteLicenseLoaded = (remoteLicenseUrl == null || remoteLicenseUrl.isEmpty());
        }

        void ensureKeysLoaded() {
            if (remoteLicenseLoaded || remoteLicenseUrl == null) {
                return;
            }
            synchronized (licenseLock) {
                if (remoteLicenseLoaded || licenseAttempts >= MAX_LICENSE_ATTEMPTS) {
                    return;
                }
                licenseAttempts++;
                DataSource keyDs = upstreamFactory.createDataSource();
                try {
                    keyDs.open(new DataSpec(Uri.parse(remoteLicenseUrl)));
                    ByteArrayOutputStream out = new ByteArrayOutputStream(1024);
                    byte[] buf = new byte[2048];
                    int n;
                    while ((n = keyDs.read(buf, 0, buf.length)) != C.RESULT_END_OF_INPUT) {
                        if (out.size() + n > MAX_LICENSE_BYTES) {
                            break;
                        }
                        out.write(buf, 0, n);
                    }
                    String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                    Map<String, byte[]> fetched = ClearKeyHelper.parseAnyLocalKeyMap(text);
                    if (!fetched.isEmpty()) {
                        sharedState.addKeys(fetched);
                        remoteLicenseLoaded = true;
                    } else if (appContext != null) {
                        ErrorLogger.logError(
                                appContext,
                                "DRM",
                                "Empty ClearKey response (attempt " + licenseAttempts + ") from " + remoteLicenseUrl,
                                null);
                    }
                } catch (Exception e) {
                    if (appContext != null) {
                        ErrorLogger.logError(
                                appContext,
                                "DRM",
                                "Failed to fetch ClearKey (attempt " + licenseAttempts + ") from " + remoteLicenseUrl,
                                e);
                    }
                } finally {
                    try {
                        keyDs.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new CencDecryptingDataSource(upstreamFactory.createDataSource(), sharedState, this);
        }
    }

    private final DataSource upstream;
    private final CencMp4Decryptor.CencState state;
    private final Factory factory;

    @Nullable
    private byte[] buffer;
    private int bufferPos;
    private int bufferEnd;
    @Nullable
    private Uri lastUri;
    private Map<String, List<String>> lastHeaders = Collections.emptyMap();

    CencDecryptingDataSource(
            @NonNull DataSource upstream,
            @NonNull CencMp4Decryptor.CencState state,
            @NonNull Factory factory) {
        this.upstream = upstream;
        this.state = state;
        this.factory = factory;
    }

    @Override
    public void addTransferListener(@NonNull TransferListener transferListener) {
        upstream.addTransferListener(transferListener);
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws IOException {
        factory.ensureKeysLoaded();

        DataSpec fetchSpec = dataSpec.position > 0
                ? dataSpec.buildUpon().setPosition(0).setLength(C.LENGTH_UNSET).build()
                : dataSpec;

        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        byte[] chunk = new byte[16 * 1024];
        try {
            upstream.open(fetchSpec);
            lastUri = upstream.getUri();
            lastHeaders = upstream.getResponseHeaders();
            int n;
            while ((n = upstream.read(chunk, 0, chunk.length)) != C.RESULT_END_OF_INPUT) {
                if (baos.size() + n > MAX_BUFFER_BYTES) {
                    throw new IOException("Segment exceeds decrypt buffer limit");
                }
                baos.write(chunk, 0, n);
            }
        } finally {
            try {
                upstream.close();
            } catch (IOException ignored) {
            }
        }

        String uriForTrack = lastUri != null ? lastUri.toString() : dataSpec.uri.toString();
        byte[] transformed = CencMp4Decryptor.transformIfNeeded(baos.toByteArray(), state, uriForTrack);
        int start = (int) Math.min(dataSpec.position, transformed.length);
        int end = dataSpec.length == C.LENGTH_UNSET
                ? transformed.length
                : (int) Math.min(transformed.length, dataSpec.position + dataSpec.length);

        this.buffer = transformed;
        this.bufferPos = start;
        this.bufferEnd = Math.max(start, end);
        return this.bufferEnd - this.bufferPos;
    }

    @Override
    public int read(@NonNull byte[] target, int offset, int length) {
        if (length == 0) {
            return 0;
        }
        if (buffer == null || bufferPos >= bufferEnd) {
            return C.RESULT_END_OF_INPUT;
        }
        int toRead = Math.min(length, bufferEnd - bufferPos);
        System.arraycopy(buffer, bufferPos, target, offset, toRead);
        bufferPos += toRead;
        return toRead;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return lastUri;
    }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return lastHeaders;
    }

    @Override
    public void close() {
        buffer = null;
        bufferPos = 0;
        bufferEnd = 0;
    }
}
