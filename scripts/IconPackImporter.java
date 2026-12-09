import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * 把成品图标（1024 圆角方图）拆成 Android 所需的两套资源：
 *  1) 传统图标：mipmap-*dpi/ic_launcher(.round).png
 *  2) 自适应前景：mipmap-xxxhdpi/ic_launcher_foreground.png（432px，内容占 88%，
 *     留出遮罩安全区；纯黑背景由 adaptive-icon 的 background 层提供）
 */
public class IconPackImporter {

    public static void main(String[] args) throws Exception {
        File src = new File(args[0]);
        String resRoot = args[1];
        BufferedImage art = ImageIO.read(src);
        if (art == null) {
            throw new IllegalStateException("读不到源图: " + src);
        }

        int[] sizes = {48, 72, 96, 144, 192};
        String[] dirs = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        for (int i = 0; i < sizes.length; i++) {
            File dir = new File(resRoot, "mipmap-" + dirs[i]);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("无法创建目录: " + dir);
            }
            ImageIO.write(scale(art, sizes[i], false), "png", new File(dir, "ic_launcher.png"));
            ImageIO.write(scale(art, sizes[i], true), "png", new File(dir, "ic_launcher_round.png"));
            System.out.println("传统图标 " + dirs[i] + " " + sizes[i] + "px");
        }

        // 自适应前景：432 = 108dp * 4x
        // 原图内容并未居中（YU 偏左、v2 挂右），必须按内容包围盒重新居中，
        // 否则圆形遮罩会把 v2 切掉。
        int[] box = contentBox(art, 0xFF060907);
        System.out.println("内容包围盒: x " + box[0] + ".." + box[2] + ", y " + box[1] + ".." + box[3]);

        int bboxW = box[2] - box[0];
        int bboxH = box[3] - box[1];
        int canvas = 432;                 // 108dp * 4x
        float targetW = 60f / 108f;       // 内容宽度占画布比例，保证落在 66dp 安全圆内
        float sx = (canvas * targetW) / bboxW;
        float sy = (canvas * targetW) / bboxW; // 等比缩放

        BufferedImage fg = new BufferedImage(canvas, canvas, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = fg.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        float dx = canvas / 2f - (box[0] + bboxW / 2f) * sx;
        float dy = canvas / 2f - (box[1] + bboxH / 2f) * sy;
        g.translate(dx, dy);
        g.scale(sx, sy);
        g.drawImage(art, 0, 0, null);
        g.dispose();

        File xxx = new File(resRoot, "mipmap-xxxhdpi");
        ImageIO.write(fg, "png", new File(xxx, "ic_launcher_foreground.png"));
        System.out.println("自适应前景 432px（内容宽 " + Math.round(targetW * 100) + "% 画布，占安全圆内）");
    }

    /** 扫描非底色像素的包围盒，返回 {x1,y1,x2,y2}。 */
    private static int[] contentBox(BufferedImage img, int bg) {
        int x1 = img.getWidth(), y1 = img.getHeight(), x2 = 0, y2 = 0;
        int bgRgb = bg & 0xFFFFFF;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int p = img.getRGB(x, y);
                int a = (p >>> 24) & 0xFF;
                if (a < 16) {
                    continue;
                }
                if ((p & 0xFFFFFF) == bgRgb) {
                    continue;
                }
                if (x < x1) x1 = x;
                if (y < y1) y1 = y;
                if (x > x2) x2 = x;
                if (y > y2) y2 = y;
            }
        }
        return new int[]{x1, y1, x2 + 1, y2 + 1};
    }

    private static BufferedImage scale(BufferedImage src, int size, boolean round) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (round) {
            g.setClip(new Ellipse2D.Float(0, 0, size, size));
            // 稍微放大，避免圆角透明区在圆形遮罩边缘露白
            float over = 1.04f;
            int s2 = Math.round(size * over);
            int off = (size - s2) / 2;
            g.drawImage(src, off, off, s2, s2, null);
        } else {
            g.drawImage(src, 0, 0, size, size, null);
        }
        g.dispose();
        return out;
    }
}
