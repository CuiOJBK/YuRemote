# R8 规则：只用反射/系统实例化的类必须保留
-keep class com.yu.remote.MainActivity { *; }
-keep class com.yu.remote.ScanActivity { *; }
-keep class com.yu.remote.WebConsoleActivity { *; }
-keep class com.yu.remote.WifiActivity { *; }
-keep class com.yu.remote.LanBlockActivity { *; }
-keep class com.yu.remote.DeviceActivity { *; }
-keep class com.yu.remote.LicenseActivity { *; }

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
