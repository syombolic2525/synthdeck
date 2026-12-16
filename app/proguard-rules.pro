# To enable ProGuard in your project, edit project.properties
# to define the proguard.config property as described in that file.
#
# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in ${sdk.dir}/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the ProGuard
# include property in project.properties.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Keep JNIHandler class, native methods, and static callbacks resolved from native C code
# (jni/timidity/helper/helper.c and jni/sox/soxhelper/helper.c).
-keep class com.xperia64.timidityae.JNIHandler {
    native <methods>;
    static void buffit(byte[], int);
    static void outputFloat(float[], int, int);
    static void buffsox(float[], int);
    static void flushTrack();
    static boolean readyToRenderSong();
    static int bufferSize();
    static long getPlayedFramesForTimidity();
    static void controlCallback(int);
    static int getRate();
    static void finishCallback();
    static void initSeekBar(int);
    static void updateSeekBar(int, int);
    static void updateLyrics(byte[]);
    static void updateMaxChannels(int);
    static void updateProgramInfo(int, int);
    static void updateBankInfo(int, int);
    static void updateVolInfo(int, int);
    static void updateDrumInfo(int, int);
    static void updateTempo(int, int);
    static void updateMaxVoice(int);
    static void updateKey(int);
    static void updateCmsg(byte[]);
    static void soxOverDone();
}
