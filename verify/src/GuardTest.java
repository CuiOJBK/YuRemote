import com.yu.remote.ApiClient;
public class GuardTest {
    static void run(String raw) {
        try {
            ApiClient c = new ApiClient(raw);
            System.out.print(raw + " -> normalize=" + c.baseUrl() + " ");
            c.state();
            System.out.println("| 连通");
        } catch (ApiClient.ApiException e) {
            System.out.println("| ApiException[0] " + e.getMessage());
        } catch (Throwable t) {
            System.out.println("| 未捕获 " + t.getClass().getName());
        }
    }
    public static void main(String[] a) {
        run("fe80::1");
        run("[fe80::1]:8080");
        run("2408:8207::1");
        run("192.168.3.240");
    }
}
