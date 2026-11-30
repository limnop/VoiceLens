package com.voicelens;

interface IVoiceLensShell {
    void destroy() = 16777114;
    String focusedPackage() = 0;
    boolean setBatteryExemption(boolean enabled) = 1;
    String openConversation(long token, String packageName) = 2;
    String captureConversation(long token) = 3;
    void closeConversation(long token) = 4;
}
