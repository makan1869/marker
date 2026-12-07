import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Draws the Marker logo (a geometric "M" in the Kotlin gradient on a cream paper tile) as a 1024x1024 PNG.
 * Run through scripts/generate_icon.sh, which also builds the macOS .icns from it.
 *
 * Usage: java scripts/generate_icon.java <output.png>
 */
public class generate_icon {
    private static final int SIZE = 1024;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: java generate_icon.java <output.png>");
            System.exit(2);
        }
        BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        // macOS icon grid: an 824px rounded square centred in the 1024px canvas.
        double inset = 100, body = 824, arc = 370;

        // Soft shadow under the tile.
        for (int i = 24; i >= 1; i--) {
            g.setColor(new Color(60, 40, 20, 3));
            g.fill(new RoundRectangle2D.Double(inset - i * 0.5, inset + 10 - i * 0.2 + i * 0.6, body + i, body + i * 0.4, arc + i, arc + i));
        }

        // Paper tile: cream, slightly lighter at the top, with a thin warm edge.
        RoundRectangle2D tile = new RoundRectangle2D.Double(inset, inset, body, body, arc, arc);
        g.setPaint(new GradientPaint(0, (float) inset, new Color(0xFBF7EE), 0, (float) (inset + body), new Color(0xEFE6D2)));
        g.fill(tile);
        g.setStroke(new BasicStroke(4f));
        g.setColor(new Color(0xDCCFB5));
        g.draw(tile);

        // The "M": two stems joined by a V whose edges are parallel, so the strokes have an even weight.
        Path2D m = new Path2D.Double();
        double[][] points = {
            {252, 742}, {252, 282}, {382, 282}, {512, 462}, {642, 282}, {772, 282},
            {772, 742}, {662, 742}, {662, 432}, {512, 640}, {362, 432}, {362, 742},
        };
        m.moveTo(points[0][0], points[0][1]);
        for (int i = 1; i < points.length; i++) m.lineTo(points[i][0], points[i][1]);
        m.closePath();

        // Kotlin brand gradient, coral at the bottom left through magenta to purple at the top right.
        g.setPaint(new LinearGradientPaint(
            new Point2D.Double(252, 742), new Point2D.Double(772, 282),
            new float[] {0f, 0.5f, 1f},
            new Color[] {new Color(0xE44857), new Color(0xC811E1), new Color(0x7F52FF)}
        ));
        g.fill(m);
        g.dispose();

        ImageIO.write(image, "png", new File(args[0]));
    }
}
