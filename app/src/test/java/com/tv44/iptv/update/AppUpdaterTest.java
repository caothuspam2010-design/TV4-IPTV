package com.tv44.iptv.update;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AppUpdaterTest {

    @Test
    public void parseUpdateJson_parsesValidPayloadAndComparesVersions() {
        String json = "{"
                + "\"versionCode\": 9,"
                + "\"versionName\": \"2.7\","
                + "\"apkUrl\": \"https://github.com/user/repo/releases/download/v2.7/TV4-IPTV-v2.7.apk\","
                + "\"changelog\": \"- Sửa lỗi\\n- Nhanh hơn\""
                + "}";

        AppUpdater.UpdateInfo info = AppUpdater.parseUpdateJson(json);
        assertNotNull(info);
        assertEquals(9, info.versionCode);
        assertEquals("2.7", info.versionName);
        assertEquals("https://github.com/user/repo/releases/download/v2.7/TV4-IPTV-v2.7.apk", info.apkUrl);
        assertEquals("- Sửa lỗi\n- Nhanh hơn", info.changelog);
        assertTrue(info.isNewerThan(8));
        assertFalse(info.isNewerThan(9));
    }

    @Test
    public void parseUpdateJson_rejectsInvalidOrIncompleteJson() {
        assertNull(AppUpdater.parseUpdateJson(""));
        assertNull(AppUpdater.parseUpdateJson("{}"));
        assertNull(AppUpdater.parseUpdateJson("{\"versionCode\":9,\"versionName\":\"2.7\"}"));
    }

    @Test
    public void defaultUpdateUrl_pointsToGithubRawVersionJson() {
        assertEquals(
                "https://raw.githubusercontent.com/caothuspam2010-design/TV4-IPTV/main/version.json",
                com.tv44.iptv.storage.AppPrefs.DEFAULT_UPDATE_URL);
    }
}
