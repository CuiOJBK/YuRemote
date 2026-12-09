package android.content;
public class Context {
    public static final String WIFI_SERVICE = "wifi";
    public Context getApplicationContext() { return this; }
    public Object getSystemService(String name) { return new android.net.wifi.WifiManager(); }
}
