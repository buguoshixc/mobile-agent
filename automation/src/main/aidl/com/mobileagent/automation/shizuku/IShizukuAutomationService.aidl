package com.mobileagent.automation.shizuku;

import android.os.ParcelFileDescriptor;

interface IShizukuAutomationService {
    // AIDL requires either every method or no method to declare a transaction id. All methods use
    // explicit ids so destroy() can keep Shizuku's reserved id 16777114.
    void destroy() = 16777114;
    byte[] takeScreenshotPng() = 2;
    String dumpUiHierarchyXml() = 3;
    boolean tap(int x, int y) = 4;
    boolean longPress(int x, int y, long durationMs) = 5;
    boolean swipe(int x1, int y1, int x2, int y2, long durationMs) = 6;
    boolean inputTextAscii(String text) = 7;
    boolean pressKeyCode(int keyCode) = 8;
    boolean startApp(String packageName) = 9;
    String getForegroundComponent() = 10;
    ParcelFileDescriptor takeScreenshotPfd() = 11;

    // v0.2 Headless Virtual Display & displayId-routed automation primitives
    int createVirtualDisplay(String name, int width, int height, int densityDpi) = 12;
    boolean releaseVirtualDisplay(int displayId) = 13;
    ParcelFileDescriptor takeScreenshotPfdForDisplay(int displayId) = 14;
    String dumpUiHierarchyXmlForDisplay(int displayId) = 15;
    boolean tapOnDisplay(int displayId, int x, int y) = 16;
    boolean longPressOnDisplay(int displayId, int x, int y, long durationMs) = 17;
    boolean swipeOnDisplay(int displayId, int x1, int y1, int x2, int y2, long durationMs) = 18;
    boolean inputTextAsciiOnDisplay(int displayId, String text) = 19;
    boolean pressKeyCodeOnDisplay(int displayId, int keyCode) = 20;
    boolean startAppOnDisplay(int displayId, String packageName) = 21;
    String getForegroundComponentForDisplay(int displayId) = 22;
    boolean bringAppToMainDisplay(String packageName) = 23;
    String getLastVirtualDisplayError() = 24;
    ParcelFileDescriptor dumpUiHierarchyPfdForDisplay(int displayId) = 25;

    // v0.3 Safe URL / Deep-link navigation routed by displayId
    boolean openUrlOnDisplay(int displayId, String url) = 26;
}
