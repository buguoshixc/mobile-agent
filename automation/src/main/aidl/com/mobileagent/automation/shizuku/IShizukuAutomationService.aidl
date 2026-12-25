package com.mobileagent.automation.shizuku;

import android.os.ParcelFileDescriptor;

interface IShizukuAutomationService {
    // AIDL requires either every method or no method to declare a transaction id. All methods use
    // explicit ids so destroy() can keep Shizuku's reserved id 16777114.
    void destroy() = 16777114;
    String execCommand(String command) = 1;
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
}
