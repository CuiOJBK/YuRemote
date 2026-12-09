import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * 生成 YU Hub 传统方形/圆形图标（API 21-25 兜底）。
 *
 * 构图：YU 居中为主视觉，v2 落在右下角作辅助标识，全部控制在 66dp 安全圆内，
 * 保证圆形/方形遮罩下都不被裁切。
 */
public class IconGen {

    private static final Color BG_TOP = new Color(0x0B, 0x12, 0x10);
    private static final Color BG_BOTTOM = new Color(0x16, 0x26, 0x20);
    private static final Color ACCENT = new Color(0x7F, 0xE3, 0xB8);
    private static final Color ACCENT_SOFT = new Color(0x7F, 0xE3, 0xB8, 235);

    public static void main(String[] args) throws Exception {
        String outRoot = args[0];
        int[] sizes = {48, 72, 96, 144, 192};
        String[] dirs = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        for (int i = 0; i < sizes.length; i++) {
            File dir = new File(outRoot, "mipmap-" + dirs[i]);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IllegalStateException("无法创建目录: " + dir);
            }
            ImageIO.write(render(sizes[i], false), "png", new File(dir, "ic_launcher.png"));
            ImageIO.write(render(sizes[i], true), "png", new File(dir, "ic_launcher_round.png"));
            System.out.println("生成 " + dirs[i] + " " + sizes[i] + "px");
        }
    }

    private static BufferedImage render(int s, boolean round) {
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        Shape clip = round
                ? new Ellipse2D.Float(0, 0, s, s)
                : new RoundRectangle2D.Float(0, 0, s, s, s * 0.44f, s * 0.44f);
        g.setClip(clip);

        // 底色
        g.setPaint(new GradientPaint(0, 0, BG_TOP, 0, s, BG_BOTTOM));
        g.fillRect(0, 0, s, s);

        // 顶部柔光，把视觉重心留在上半部
        RadialGradientPaint glow = new RadialGradientPaint(
                new Point2D.Float(s / 2f, s * 0.24f), s * 0.64f,
                new float[]{0f, 1f},
                new Color[]{new Color(ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue(), 34),
                        new Color(ACCENT.getRed(), ACCENT.getGreen(), ACCENT.getBlue(), 0)});
        g.setPaint(glow);
        g.fillRect(0, 0, s, s);

        float k = s / 108f; // 以 108 设计栅格换算

        // ---- YU 主视觉（居中，字距留出负空间）----
        g.setColor(ACCENT);
        g.setStroke(new BasicStroke(7.4f * k, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        Path2D y = new Path2D.Float();
        y.moveTo(37 * k, 36 * k);
        y.lineTo(44 * k, 47 * k);
        y.lineTo(51 * k, 36 * k);
        y.moveTo(44 * k, 47 * k);
        y.lineTo(44 * k, 58 * k);
        g.draw(y);

        Path2D u = new Path2D.Float();
        u.moveTo(61 * k, 36 * k);
        u.lineTo(61 * k, 52 * k);
        u.quadTo(66 * k, 59 * k, 71 * k, 52 * k);
        u.lineTo(71 * k, 36 * k);
        g.draw(u);

        // ---- v2 辅助标识（右下，靠尺寸与位置弱化，而非透明）----
        g.setColor(ACCENT_SOFT);
        g.setStroke(new BasicStroke(3.6f * k, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        Path2D v = new Path2D.Float();
        v.moveTo(62.5f * k, 65.5f * k);
        v.lineTo(65.6f * k, 73.5f * k);
        v.moveTo(68.7f * k, 65.5f * k);
        v.lineTo(65.6f * k, 73.5f * k);
        g.draw(v);

        Path2D two = new Path2D.Float();
        two.moveTo(70.4f * k, 68.8f * k);
        two.quadTo(73.9f * k, 64.6f * k, 77.2f * k, 68.8f * k);
        two.lineTo(70.8f * k, 73.5f * k);
        two.lineTo(78.6f * k, 73.5f * k);
        g.draw(two);

        g.dispose();
        return img;
    }
}
