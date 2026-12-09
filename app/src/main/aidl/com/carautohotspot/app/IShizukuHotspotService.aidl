package com.carautohotspot.app;

interface IShizukuHotspotService {
    boolean setHotspotEnabled(boolean enable) = 1;
    void destroy() = 16777114;
}
