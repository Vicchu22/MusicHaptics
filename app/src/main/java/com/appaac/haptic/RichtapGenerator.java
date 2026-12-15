package com.appaac.haptic;

/** JNI bridge to RichTap's audio-to-vibration generator (libaudio2vib.so, taken from RichTap's own Muse app). */
public class RichtapGenerator {
    static { System.loadLibrary("audio2vib"); }
    public static native boolean audio2vib(short[] pcmMono16, int sampleRate, String outHePath);
    public static native int getVersion();
    public static native boolean music2vib(int mode, short[] pcmMono16, int sampleRate, String outHePath);
}
