package com.tv44.iptv.player;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Lightweight Media3 HttpDataSource backed by OkHttp 3.12 (API 19 compatible),
 * giving ExoPlayer automatic FallbackDns (DoH), Conscrypt TLS 1.3/1.2, Mozilla CA TrustBundle,
 * connection pooling, and cross-protocol redirects.
 */
@UnstableApi
public final class OkHttpStreamDataSource extends BaseDataSource implements HttpDataSource {

    public static final class Factory implements HttpDataSource.Factory {
        private final Call.Factory callFactory;
        private final RequestProperties defaultRequestProperties = new RequestProperties();
        @Nullable
        private String userAgent;

        public Factory(@NonNull Call.Factory callFactory) {
            this.callFactory = callFactory;
        }

        @NonNull
        public Factory setUserAgent(@Nullable String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        @NonNull
        @Override
        public Factory setDefaultRequestProperties(@NonNull Map<String, String> defaultProperties) {
            defaultRequestProperties.clearAndSet(defaultProperties);
            return this;
        }

        @NonNull
        @Override
        public HttpDataSource createDataSource() {
            return new OkHttpStreamDataSource(callFactory, userAgent, defaultRequestProperties);
        }
    }

    private final Call.Factory callFactory;
    @Nullable
    private final String userAgent;
    private final RequestProperties defaultRequestProperties;
    private final RequestProperties requestProperties = new RequestProperties();

    @Nullable
    private DataSpec dataSpec;
    @Nullable
    private Response response;
    @Nullable
    private InputStream responseByteStream;
    private boolean opened;
    private long bytesToRead;
    private long bytesRead;

    OkHttpStreamDataSource(
            @NonNull Call.Factory callFactory,
            @Nullable String userAgent,
            @NonNull RequestProperties defaultRequestProperties) {
        super(/* isNetwork= */ true);
        this.callFactory = callFactory;
        this.userAgent = userAgent;
        this.defaultRequestProperties = defaultRequestProperties;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return response != null ? Uri.parse(response.request().url().toString()) : null;
    }

    @Override
    public int getResponseCode() {
        return response == null ? -1 : response.code();
    }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return response == null ? Collections.emptyMap() : response.headers().toMultimap();
    }

    @Override
    public void setRequestProperty(@NonNull String name, @NonNull String value) {
        requestProperties.set(name, value);
    }

    @Override
    public void clearRequestProperty(@NonNull String name) {
        requestProperties.remove(name);
    }

    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws HttpDataSourceException {
        this.dataSpec = dataSpec;
        this.bytesRead = 0;
        this.bytesToRead = 0;
        transferInitializing(dataSpec);

        Request request = makeRequest(dataSpec);
        Response localResponse;
        try {
            localResponse = callFactory.newCall(request).execute();
            this.response = localResponse;
            ResponseBody body = localResponse.body();
            this.responseByteStream = body != null ? body.byteStream() : null;
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }

        int responseCode = localResponse.code();
        if (!localResponse.isSuccessful()) {
            Map<String, List<String>> headers = localResponse.headers().toMultimap();
            closeConnectionQuietly();
            throw new InvalidResponseCodeException(
                    responseCode,
                    localResponse.message(),
                    /* cause= */ null,
                    headers,
                    dataSpec,
                    new byte[0]);
        }

        ResponseBody body = localResponse.body();
        long bytesToSkip = (responseCode == 200 && dataSpec.position != 0) ? dataSpec.position : 0;
        long contentLength = body != null ? body.contentLength() : -1L;
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesToRead = dataSpec.length;
        } else if (contentLength != -1L) {
            bytesToRead = Math.max(0L, contentLength - bytesToSkip);
        } else {
            bytesToRead = C.LENGTH_UNSET;
        }

        opened = true;
        transferStarted(dataSpec);
        if (bytesToSkip > 0) {
            try {
                skipFully(bytesToSkip, dataSpec);
            } catch (HttpDataSourceException e) {
                closeConnectionQuietly();
                opened = false;
                throw e;
            }
        }
        return bytesToRead;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws HttpDataSourceException {
        if (length == 0) {
            return 0;
        }
        try {
            if (bytesToRead != C.LENGTH_UNSET) {
                long bytesRemaining = bytesToRead - bytesRead;
                if (bytesRemaining == 0) {
                    return C.RESULT_END_OF_INPUT;
                }
                length = (int) Math.min(length, bytesRemaining);
            }
            if (responseByteStream == null) {
                return C.RESULT_END_OF_INPUT;
            }
            int read = responseByteStream.read(buffer, offset, length);
            if (read == -1) {
                return C.RESULT_END_OF_INPUT;
            }
            bytesRead += read;
            bytesTransferred(read);
            return read;
        } catch (InterruptedIOException e) {
            throw new HttpDataSourceException(
                    e,
                    dataSpec != null ? dataSpec : new DataSpec(Uri.EMPTY),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    HttpDataSourceException.TYPE_READ);
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(
                    e,
                    dataSpec != null ? dataSpec : new DataSpec(Uri.EMPTY),
                    HttpDataSourceException.TYPE_READ);
        }
    }

    @Override
    public void close() {
        if (opened) {
            opened = false;
            transferEnded();
            closeConnectionQuietly();
        }
    }

    @NonNull
    private Request makeRequest(@NonNull DataSpec dataSpec) throws HttpDataSourceException {
        HttpUrl url = HttpUrl.parse(dataSpec.uri.toString());
        if (url == null) {
            throw new HttpDataSourceException(
                    "Malformed URL: " + dataSpec.uri,
                    dataSpec,
                    PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                    HttpDataSourceException.TYPE_OPEN);
        }

        Request.Builder builder = new Request.Builder().url(url);
        Map<String, String> mergedHeaders = new HashMap<>();
        mergedHeaders.putAll(defaultRequestProperties.getSnapshot());
        mergedHeaders.putAll(requestProperties.getSnapshot());
        mergedHeaders.putAll(dataSpec.httpRequestHeaders);

        boolean hasUa = false;
        for (Map.Entry<String, String> entry : mergedHeaders.entrySet()) {
            if ("User-Agent".equalsIgnoreCase(entry.getKey())) {
                hasUa = true;
            }
            builder.header(entry.getKey(), entry.getValue());
        }
        if (!hasUa && userAgent != null && !userAgent.isEmpty()) {
            builder.header("User-Agent", userAgent);
        }

        String rangeHeader = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length);
        if (rangeHeader != null) {
            builder.header("Range", rangeHeader);
        }
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            builder.header("Accept-Encoding", "identity");
        }
        RequestBody requestBody = null;
        if (dataSpec.httpBody != null) {
            requestBody = RequestBody.create(null, dataSpec.httpBody);
        } else if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST) {
            requestBody = RequestBody.create(null, new byte[0]);
        }
        builder.method(dataSpec.getHttpMethodString(), requestBody);
        return builder.build();
    }

    private void skipFully(long bytesToSkip, @NonNull DataSpec dataSpec) throws HttpDataSourceException {
        if (bytesToSkip == 0 || responseByteStream == null) {
            return;
        }
        byte[] skipBuffer = new byte[4096];
        try {
            long remaining = bytesToSkip;
            while (remaining > 0) {
                int toRead = (int) Math.min(remaining, skipBuffer.length);
                int read = responseByteStream.read(skipBuffer, 0, toRead);
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException();
                }
                if (read == -1) {
                    throw new HttpDataSourceException(
                            dataSpec,
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                            HttpDataSourceException.TYPE_OPEN);
                }
                remaining -= read;
                bytesTransferred(read);
            }
        } catch (IOException e) {
            if (e instanceof HttpDataSourceException) {
                throw (HttpDataSourceException) e;
            }
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        }
    }

    private void closeConnectionQuietly() {
        if (response != null) {
            ResponseBody body = response.body();
            if (body != null) {
                try {
                    body.close();
                } catch (Exception ignored) {
                }
            }
            response = null;
        }
        responseByteStream = null;
    }
}
