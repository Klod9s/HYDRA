// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ReleaseUpdateClientInstrumentedTest {
    private JSONObject release(String tag, String file, String state) throws Exception {
        JSONObject asset = new JSONObject().put("name", file).put("state", state);
        return new JSONObject().put("tag_name", tag).put("body", "## Changes\n- New controls")
                .put("assets", new JSONArray().put(asset));
    }

    @Test public void onlyPublishedNewerApksAreOffered() throws Exception {
        JSONArray data = new JSONArray()
                .put(release("v3.0.0", "test.apk", "uploaded").put("draft", true))
                .put(release("v2.9.0", "test.apk", "uploaded").put("prerelease", true))
                .put(release("v2.8.0", "test.apk", "new"))
                .put(release("v2.7.0", "source.zip", "uploaded"))
                .put(release("v1.10.0", "HYDRA.APK", "uploaded"))
                .put(release("v1.9.0", "HYDRA.apk", "uploaded"));
        ReleaseUpdateClient.Release result = ReleaseUpdateClient.select(data, "1.1.0");
        assertEquals("https://github.com/Klod9s/HYDRA/releases/tag/v1.10.0", result.url());
        assertEquals("Changes\n• New controls", result.notes);
        assertNull(ReleaseUpdateClient.select(data, "1.10.0"));
    }
}
