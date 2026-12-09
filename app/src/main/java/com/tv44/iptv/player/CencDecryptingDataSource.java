package com.tv44.iptv.player;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Media3 DataSource wrapper that buffers DASH MPD manifests and fMP4 segments (init/media),
 * strips ContentProtection tags from MPD XML, and decrypts CENC AES-128-CTR segments in software
 * using ClearKey keys before handing plaintext bytes to ExoPlayer.
 */
@UnstableApi
public final class CencDecryptingDataSource implements DataSource {
    private static final int MAX_BUFFER_BYTES = 8 * 1024 * 1024;

    public static final class Factory implements DataSource.Factory {
        private final DataSource.Factory upstreamFactory;
        private final CencMp4Decryptor.CencState sharedState;

        public Factory(
                @NonNull DataSource.Factory upstreamFactory,
                @NonNull Map<String, byte[]> kidToKey) {
            this.upstreamFactory = upstreamFactory;
            this.sharedState = new CencMp4Decryptor.CencState(kidToKey);
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new CencDecryptingDataSource(upstreamFactory.createDataSource(), sharedState);
        }
    }

    private final DataSource upstream;
    private final CencMp4Decryptor.CencState state;

    @Nullable
    private byte[] buffer;
    private int bufferPos;
    private int bufferEnd;
    @Nullable
    private Uri lastUri;
    private Map<String, List<String>> lastHeaders = Collections.emptyMap();

    CencDecryptingDataSource(
            @NonNull DataSource upstream,
            @NonNull CencMp4Decryptor.CencState state) {
        this.upstream = upstream;
        this.state = state;
    }

    @Override
    public void addTransferListener(@NonNull TransferListener transferListener) {
        upstream.addTransferListener(transferListener);
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws IOException {
        // Fetch full resource (or requested range) from upstream, then decrypt if MPD/fMP4.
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

        byte[] transformed = CencMp4Decryptor.transformIfNeeded(baos.toByteArray(), state);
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
