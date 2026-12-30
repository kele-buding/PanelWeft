package org.panelweft.ui;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;
import org.panelweft.api.Kind;

/** Original 24-unit line drawings. The same paths are used by controls and the graph. */
public enum Icon {
    HOME("M2.5 11L12 3L21.5 11M5 9.5V21H10V15H14V21H19V9.5"),
    REVIEW("M3 6L5 8L9 4M12 6H21M3 13L5 15L9 11M12 13H21M5 20H8M12 20H21"),
    PLAN("M3 4H13V8H3ZM11 16H21V20H11ZM6 8V18H11M9 16L11 18L9 20M16 6H21"),
    GENERATE("M4 20L2.5 18.5L14 7L17 10L5.5 21.5ZM11 10L14 13M6 3V9M3 6H9M19 14V20M16 17H22M19 2V6M17 4H21"),
    PROJECT("M3 4H12V14H3ZM16 4H21V20H16ZM3 18H11M3 20H11"),
    FOLDER("M2.5 6Q2.5 4 4 4H9L12 7H20Q21.5 7 21.5 9V18Q21.5 20 20 20H4Q2.5 20 2.5 18Z"),
    FILE("M5 3H14L19 8V21H5ZM14 3V8H19M9 12H15M9 16H15"),
    BOOK("M12 6Q7 3 2 5V19Q7 17 12 20Q17 17 22 19V5Q17 3 12 6V20"),
    CHARACTER("M16 8A4 4 0 1 1 8 8A4 4 0 1 1 16 8M4 21Q4 15 12 15T20 21"),
    SCENE("M2 19L9 8L14 15L17 11L22 19ZM18 5A2 2 0 1 1 14 5A2 2 0 0 1 18 5"),
    PROP("M12 2L21 7V17L12 22L3 17V7ZM3 7L12 12L21 7M12 12V22M7 5L16 9.5"),
    SCRIPT("M5 3H19V21H5ZM9 7H15M9 11H15M9 15H12"),
    IMAGE("M3 4H21V20H3ZM3 16L9 10L14 15L17 12L21 16M17.5 8A1.5 1.5 0 1 1 14.5 8A1.5 1.5 0 1 1 17.5 8"),
    SHOT("M2.5 4H21.5V20H2.5ZM9 4V20M9 11H21"),
    PAGE("M5 2H19V22H5ZM5 11H19M12 11V22"),
    GRAPH("M2 9H8V15H2ZM15 3H21V9H15ZM15 15H21V21H15ZM8 12H11V6H15M11 12V18H15"),
    HISTORY("M3 10A9 9 0 1 1 5 18M3 4V10H9M12 7V12L16 14"),
    SETTINGS("M3 6H8M12 6H21M3 12H14M18 12H21M3 18H6M10 18H21M8 4H12V8H8ZM14 10H18V14H14ZM6 16H10V20H6Z"),
    SEARCH("M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10M15 15L21 21"),
    REFRESH("M4 10A8 8 0 0 1 18 7L21 10M21 4V10H15M20 14A8 8 0 0 1 6 17L3 14M3 20V14H9"),
    LOCATE("M19 12A7 7 0 1 1 5 12A7 7 0 1 1 19 12M12 2V7M12 17V22M2 12H7M17 12H22M11 12H13"),
    PLUS("M5 12H19M12 5V19"), MINUS("M5 12H19"),
    FIT("M3 9V3H9M15 3H21V9M3 15V21H9M15 21H21V15"),
    LAYOUT("M8 3H16V9H8ZM12 9V12H5V15M12 12H19V15M2 15H8V21H2ZM16 15H22V21H16Z"),
    UNDO("M8 5L3 10L8 15M3 10H15Q21 10 21 16V19"),
    REDO("M16 5L21 10L16 15M21 10H9Q3 10 3 16V19"),
    CLOSE("M6 6L18 18M18 6L6 18"), EXPAND("M8 5L15 12L8 19"), COLLAPSE("M5 9L12 16L19 9"),
    WARNING("M12 3L22 20H2ZM12 9V13M12 16V16.5"), CHECK("M4 12L10 18L20 6"),
    EDIT("M4 16L17 3L21 7L8 20L3 21ZM14 6L18 10"),
    FILTER("M3 5H21L14 13V19L10 21V13Z"),
    EYE("M2 12Q12 -2 22 12Q12 26 2 12ZM15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12"),
    ARROW("M3 12H21M15 6L21 12L15 18"), UP("M12 21V3M5 10L12 3L19 10"),
    DOWN("M12 3V21M5 14L12 21L19 14"),
    MORE("M5 11.5V12.5M12 11.5V12.5M19 11.5V12.5"),
    CLOCK("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12M12 7V12L16 14"),
    TRASH("M3 6H21M9 6V3H15V6M6 6L7 21H17L18 6M10 10V17M14 10V17"),
    LEFT("M3 4H21V20H3ZM9 4V20"), RIGHT("M3 4H21V20H3ZM15 4V20"),
    BOTTOM("M3 4H21V20H3ZM3 14H21"), MOON("M20 15A9 9 0 0 1 9 3A9.5 9.5 0 1 0 20 15"),
    SUN("M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12M12 2V4M12 20V22M2 12H4M20 12H22M5 5L6 6M18 18L19 19M19 5L18 6M6 18L5 19"),
    SAVE("M4 3H16L21 8V21H4ZM8 3V9H15V3M8 21V14H17V21"),
    PLAY("M7 4L20 12L7 20Z"), STACK("M12 3L22 8L12 13L2 8ZM2 12L12 17L22 12M2 16L12 21L22 16");

    private final String path;
    Icon(String path) { this.path = path; }

    public static Icon kind(Kind kind) {
        return switch (kind) {
            case NOVEL -> BOOK;
            case CHAPTER -> FILE;
            case CHARACTER -> CHARACTER;
            case SCENE -> SCENE;
            case PROP -> PROP;
            case SCRIPT -> SCRIPT;
            case SHOT -> SHOT;
            case IMAGE, FRAME -> IMAGE;
            case PAGE -> PAGE;
        };
    }

    public Node node() { return node(16); }

    public Node node(double size) {
        var shape = new SVGPath();
        shape.setContent(path);
        shape.setStrokeLineCap(StrokeLineCap.ROUND);
        shape.setStrokeLineJoin(StrokeLineJoin.ROUND);
        shape.setStrokeWidth(1.8);
        shape.setFill(null);
        shape.getStyleClass().add("glyph");
        shape.setScaleX(size / 24);
        shape.setScaleY(size / 24);
        var frame = new StackPane(new Group(shape));
        frame.setMouseTransparent(true);
        frame.setMinSize(size, size);
        frame.setPrefSize(size, size);
        frame.setMaxSize(size, size);
        return frame;
    }

    public void draw(GraphicsContext g, double x, double y, double size, Color color) {
        g.save();
        g.translate(x, y);
        g.scale(size / 24, size / 24);
        g.setStroke(color);
        g.setLineWidth(1.8);
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineJoin(StrokeLineJoin.ROUND);
        g.beginPath();
        g.appendSVGPath(path);
        g.stroke();
        g.restore();
    }
}
