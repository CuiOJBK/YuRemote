import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * 生成首页标题用的竖版标识（54x64dp 的窄长方形）。
 *
 * 原图是横向锁标（YU 宽 660px + v2 宽 160px），直接塞进竖向容器会被压得很小。
 * 这里把两段分别裁出来上下叠放：YU 占满宽度，v2 右下角收尾。
 */
public class HeaderLogo {

    // 从 1024 源图量得的内容范围
    private static final int YU_X = 182, YU_Y = 374, YU_W = 660, YU_H = 274;
    private static final int V2_X = 852, V2_Y = 550, V2_W = 160, V2_H = 99;

    /** 按不透明像素裁掉四周留白，并留 pad 像素边距。 */
    private static BufferedImage trim(BufferedImage img, int pad) {
        int x1 = img.getWidth(), y1 = img.getHeight(), x2 = -1, y2 = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) != 0) {
                    if (x < x1) x1 = x;
                    if (y < y1) y1 = y;
                    if (x > x2) x2 = x;
                    if (y > y2) y2 = y;
                }
            }
        }
        if (x2 < 0) {
            return img;
        }
        x1 = Math.max(0, x1 - pad);
        y1 = Math.max(0, y1 - pad);
        x2 = Math.min(img.getWidth() - 1, x2 + pad);
        y2 = Math.min(img.getHeight() - 1, y2 + pad);
        BufferedImage out = new BufferedImage(x2 - x1 + 1, y2 - y1 + 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(img, -x1, -y1, null);
        g.dispose();
        return out;
    }

    /** 将近黑像素置为透明，避免裁切矩形在容器上显形。 */
    private static void keyOut(BufferedImage img, int threshold) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int p = img.getRGB(x, y);
                int a = (p >>> 24) & 0xFF;
                if (a == 0) {
                    continue;
                }
                int r = (p >> 16) & 0xFF;
                int g2 = (p >> 8) & 0xFF;
                int b = p & 0xFF;
                if (Math.max(r, Math.max(g2, b)) < threshold) {
                    img.setRGB(x, y, 0);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        BufferedImage art = ImageIO.read(new File(args[0]));
        String outPath = args[1];

        int W = 216, H = 256;                 // 54dp x 64dp @4x
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int yuW = 180;
        int yuH = Math.round(yuW * (float) YU_H / YU_W);
        int v2W = 54;
        int v2H = Math.round(v2W * (float) V2_H / V2_W);
        int gap = 10;
        int blockH = yuH + gap + v2H;
        int y0 = (H - blockH) / 2;
        int yuX = (W - yuW) / 2;

        g.drawImage(art, yuX, y0, yuX + yuW, y0 + yuH,
                YU_X, YU_Y, YU_X + YU_W, YU_Y + YU_H, null);

        int v2X = W - yuX - v2W;              // 与 YU 右边缘对齐
        int v2Y = y0 + yuH + gap;
        g.drawImage(art, v2X, v2Y, v2X + v2W, v2Y + v2H,
                V2_X, V2_Y, V2_X + V2_W, V2_Y + V2_H, null);

        g.dispose();

        // 裁切会连原图底色一起带过来（比容器底色略亮），在容器上就露出一块矩形。
        // 把近黑像素抠成透明，只留字母本体，边缘自然融入容器。
        keyOut(out, 26);
        out = trim(out, 10);

        File f = new File(outPath);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建目录: " + dir);
        }
        ImageIO.write(out, "png", f);
        System.out.println("横版标识 " + out.getWidth() + "x" + out.getHeight() + " -> " + outPath);
        System.out.println("YU " + yuW + "x" + yuH + " @y" + y0 + "，v2 " + v2W + "x" + v2H + " @y" + v2Y);
    }
}
