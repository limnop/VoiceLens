package com.voicelens;

interface IVoiceLensShell {
    void destroy() = 16777114;
    boolean isChatGptFocused() = 0;
    boolean setBatteryExemption(boolean enabled) = 1;
    String openConversation(long token) = 2;
    String captureConversation(long token) = 3;
    void closeConversation(long token) = 4;
}
