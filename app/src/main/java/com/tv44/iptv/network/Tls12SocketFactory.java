package com.tv44.iptv.network;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Ensures TLS 1.3 / TLS 1.2 + Mozilla CA TrustBundle is enabled on Android 4.4 (API 19)
 * through Android 9, both for HttpsURLConnection and OkHttp.
 */
public final class Tls12SocketFactory extends SSLSocketFactory {
    private static final String[] PREFERRED_PROTOCOLS = {"TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1"};
    @Nullable
    private static volatile SSLSocketFactory installedFactory;
    @Nullable
    private static volatile X509TrustManager installedTrustManager;

    private final SSLSocketFactory delegate;

    private Tls12SocketFactory(SSLSocketFactory delegate) {
        this.delegate = delegate;
    }

    public static void enableDefaultTls12IfNeeded(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return;
        }
        try {
            X509TrustManager trustManager = TrustBundle.createCompositeTrustManager(context);
            TrustManager[] trustManagers = trustManager != null
                    ? new TrustManager[]{trustManager}
                    : null;
            SSLContext sslContext = createModernSslContext();
            sslContext.init(null, trustManagers, null);
            SSLSocketFactory factory = new Tls12SocketFactory(sslContext.getSocketFactory());
            installedFactory = factory;
            installedTrustManager = trustManager;
            SSLContext.setDefault(sslContext);
            HttpsURLConnection.setDefaultSSLSocketFactory(factory);
        } catch (Exception ignored) {
            // Fall back to system default if initialization fails
        }
    }

    @Nullable
    public static SSLSocketFactory getInstalledFactory() {
        return installedFactory;
    }

    @Nullable
    public static X509TrustManager getInstalledTrustManager() {
        return installedTrustManager;
    }

    public static void applyTo(@Nullable HttpURLConnection conn) {
        if (conn instanceof HttpsURLConnection && installedFactory != null) {
            ((HttpsURLConnection) conn).setSSLSocketFactory(installedFactory);
        }
    }

    private static SSLContext createModernSslContext() throws Exception {
        try {
            return SSLContext.getInstance("TLSv1.3");
        } catch (Exception ignored) {
        }
        try {
            return SSLContext.getInstance("TLSv1.2");
        } catch (Exception ignored) {
        }
        return SSLContext.getInstance("TLS");
    }

    @Override
    public String[] getDefaultCipherSuites() {
        return delegate.getDefaultCipherSuites();
    }

    @Override
    public String[] getSupportedCipherSuites() {
        return delegate.getSupportedCipherSuites();
    }

    @Override
    public Socket createSocket() throws IOException {
        return patch(delegate.createSocket());
    }

    @Override
    public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
        return patch(delegate.createSocket(s, host, port, autoClose));
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return patch(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return patch(delegate.createSocket(host, port, localHost, localPort));
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return patch(delegate.createSocket(host, port));
    }

    @Override
    public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
        return patch(delegate.createSocket(address, port, localAddress, localPort));
    }

    private Socket patch(Socket socket) {
        if (socket instanceof SSLSocket) {
            SSLSocket sslSocket = (SSLSocket) socket;
            String[] supported = sslSocket.getSupportedProtocols();
            if (supported != null) {
                List<String> supportedList = Arrays.asList(supported);
                List<String> enabled = new ArrayList<>();
                for (String proto : PREFERRED_PROTOCOLS) {
                    if (supportedList.contains(proto)) {
                        enabled.add(proto);
                    }
                }
                if (!enabled.isEmpty()) {
                    sslSocket.setEnabledProtocols(enabled.toArray(new String[0]));
                }
            }
        }
        return socket;
    }
}
