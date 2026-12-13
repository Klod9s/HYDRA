package com.hydra.companion;
import com.hydra.companion.IForegroundCallback;

interface IForegroundSource {
    int protocolVersion();
    void subscribe(IForegroundCallback callback);
    void unsubscribe(IForegroundCallback callback);
}
