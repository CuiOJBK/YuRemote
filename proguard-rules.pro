# R8 规则：只用反射/系统实例化的类必须保留
-keep class com.yu.remote.MainActivity { *; }
-keep class com.yu.remote.ScanActivity { *; }
-keep class com.yu.remote.WebConsoleActivity { *; }
-keep class com.yu.remote.WifiActivity { *; }
-keep class com.yu.remote.LanBlockActivity { *; }
-keep class com.yu.remote.DeviceActivity { *; }
-keep class com.yu.remote.LicenseActivity { *; }
-keep class com.yu.remote.StoreActivity { *; }
-keep class com.yu.remote.BundleUploadConfigActivity { *; }
-keep class com.yu.remote.UploadGuideActivity { *; }
# 自动更新：Manifest 注册的安装结果广播接收器（系统实例化）
-keep class com.yu.remote.UpdateInstallReceiver { *; }

# Activity 生命周期与点击回调由系统反射调用
-keepclassmembers class * extends android.app.Activity {
    public void *(android.view.View);
    protected void onActivityResult(int, int, android.content.Intent);
    protected void onCreate(android.os.Bundle);
    protected void onResume();
    protected void onPause();
    protected void onDestroy();
}

-keepattributes SourceFile,LineNumberTable

# 去掉调试日志；w/e 保留，便于线上定位
-assumenosideeffects class android.util.Log {
    public static *** d(...);
    public static *** i(...);
    public static *** v(...);
}

# ---- GeckoView 内核（以 library 身份供 R8 解析，其真正 dex 由 d8 另行生成）----
# GeckoView 代码引用到的 androidx / 可选依赖在 R8 的 classpath 里不存在，仅作告警压制；
# 运行时这些类都在 classes2.dex 里（gecko-dex）。
-dontwarn androidx.**
-dontwarn org.mozilla.**
-dontwarn org.yaml.**
-dontwarn com.google.android.gms.**

# 资源 R 类：GeckoView / androidx 的字节码在 classes2.dex 里按原名引用 R 字段，绝不能被混淆改名
-keep class org.mozilla.geckoview.R { *; }
-keep class org.mozilla.geckoview.R$* { *; }
-keep class androidx.**.R { *; }
-keep class androidx.**.R$* { *; }
