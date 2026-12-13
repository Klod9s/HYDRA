package com.hydra.companion;

oneway interface IForegroundCallback {
    void onObservation(long generation, long sequence, long observedMs, int displayId,
            String packageName, boolean valid, boolean interactive, boolean locked);
}
