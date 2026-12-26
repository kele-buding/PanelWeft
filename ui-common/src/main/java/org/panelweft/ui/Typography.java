package org.panelweft.ui;

import java.io.IOException;
import java.util.List;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

/** Request a Simplified Chinese family explicitly, including for Latin and CJK mixed runs. */
public final class Typography {
    private Typography() {}
    private static final List<String> FAMILIES = List.of("Source Han Sans SC", "Noto Sans CJK SC",
            "Noto Sans SC", "PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei", "WenQuanYi Micro Hei");
    private static final Font REGULAR = load("Regular");
    private static final Font BOLD = load("Bold");
    private static final boolean BUNDLED = REGULAR != null && BOLD != null
            && REGULAR.getFamily().equals(BOLD.getFamily()) && !REGULAR.getName().equals(BOLD.getName());
    public static final String FAMILY = BUNDLED ? REGULAR.getFamily() : choose(Font.getFamilies());

    /** Called by Application.init on the launcher thread, before the first scene or Canvas. */
    public static void initialize() { /* trigger class initialization */ }

    private static Font load(String weight) {
        try (var in = Typography.class.getResourceAsStream("fonts/SourceHanSansCN-" + weight + ".otf")) {
            return in == null ? null : Font.loadFont(in, 13);
        } catch (IOException | RuntimeException unusableFont) {
            return null;
        }
    }

    static String choose(List<String> available) {
        return FAMILIES.stream().filter(available::contains).findFirst().orElse("System");
    }

    static String css() {
        return "-fx-font-family: '" + FAMILY + "';";
    }

    public static Font font(double size, boolean bold) {
        if (BUNDLED) return new Font((bold ? BOLD : REGULAR).getName(), size);
        if (FAMILY.equals("PingFang SC")) {
            var face = new Font(FAMILY + (bold ? " Medium" : " Regular"), size);
            if (face.getFamily().equals(FAMILY)) return face;
        }
        return Font.font(FAMILY, bold ? FontWeight.BOLD : FontWeight.NORMAL, size);
    }
}
