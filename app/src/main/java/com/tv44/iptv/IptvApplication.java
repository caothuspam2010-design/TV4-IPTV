package com.tv44.iptv;

import android.os.Build;

import androidx.multidex.MultiDexApplication;

import com.tv44.iptv.logging.ErrorLogger;
import com.tv44.iptv.network.Tls12SocketFactory;

import org.conscrypt.Conscrypt;

import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.security.Security;

public class IptvApplication extends MultiDexApplication {
    @Override
    public void onCreate() {
        super.onCreate();
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                Security.insertProviderAt(Conscrypt.newProvider(), 1);
            } catch (Throwable ignored) {
                // Fall back to system security provider if Conscrypt native lib fails to load
            }
        }
        Tls12SocketFactory.enableDefaultTls12IfNeeded(this);
        ErrorLogger.installCrashHandler(this);
    }
}
