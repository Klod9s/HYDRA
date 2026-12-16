// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReleaseVersionTest {
    @Test public void comparesVersionsNumericallyAndIgnoresBuildMetadata() {
        assertTrue(ReleaseVersion.eligible("v1.10.0", false, "1.9.9"));
        assertFalse(ReleaseVersion.eligible("v1.1.0+48", false, "1.1.0"));
        assertFalse(ReleaseVersion.eligible("v1.0.0", false, "1.1.0"));
    }

    @Test public void stableInstallsSkipPreviewReleases() {
        assertFalse(ReleaseVersion.eligible("v1.2.0", true, "1.1.0"));
        assertFalse(ReleaseVersion.eligible("v1.2.0-beta.1", false, "1.1.0"));
        assertTrue(ReleaseVersion.eligible("v1.2.0-rc.10", true, "1.2.0-rc.2"));
        assertTrue(ReleaseVersion.eligible("v1.2.0", false, "1.2.0-rc.10"));
    }

    @Test public void rejectsInvalidTagsAndUnknownInstalls() {
        for (String tag : new String[]{null, "", "1.2", "v1.02.0", "1.2.0-rc.01", "v2.0.0/foo", "2.0.0?x"})
            assertFalse(ReleaseVersion.eligible(tag, false, "1.1.0"));
        assertFalse(ReleaseVersion.eligible("v2.0.0", false, null));
    }

    @Test public void checksRequireOptInAndRespectSuccessAndRetryIntervals() {
        long now = 100000000L, sixHours = 21600000L, retry = 900000L;
        assertFalse(UpdateSchedule.due(false, now, 0, 0));
        assertTrue(UpdateSchedule.due(true, now, 0, 0));
        assertFalse(UpdateSchedule.due(true, now, now - sixHours + 1, 0));
        assertTrue(UpdateSchedule.due(true, now, now - sixHours, now - sixHours));
        assertFalse(UpdateSchedule.due(true, now, 0, now - retry + 1));
        assertTrue(UpdateSchedule.due(true, now, 0, now - retry));
        assertTrue(UpdateSchedule.due(true, now, now + 1, now + 1));
    }
}
