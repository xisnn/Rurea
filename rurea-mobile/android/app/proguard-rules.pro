# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /usr/local/Cellar/android-sdk/24.3.3/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep standalone UID-2000 shell daemon entrypoint, UserService, AIDL, and provider.
-keep class com.dshpocket.agent.background.BackgroundDisplayDaemon {
    public static void main(java.lang.String[]);
}
-keep class com.dshpocket.agent.background.BackgroundDisplayUserService { *; }
-keep class com.dshpocket.agent.background.BackgroundDisplayBinderProvider { *; }
-keep class com.dshpocket.agent.background.IBackgroundDisplayService** { *; }

# 只删没用到的代码，不改名：崩溃记录只留在本机，改名后堆栈就没法读了；
# 后台守护进程也要靠类名启动。
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Tesseract 的 C++ 代码按名字读写这些类的字段和方法，aar 自己没带规则。
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
