/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.ui;

import java.util.List;
import javafx.geometry.Point2D;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import org.example.model.AirportConfiguration;

final class GateRouteMap extends Region {
    private static final double WIDTH = 540;
    private static final double HEIGHT = 356;
    private static final Color INK = Color.web("#142b4b");
    private static final Color AMBER = Color.web("#e99912");
    private static final Color GREEN = Color.web("#149d67");
    private final Canvas canvas = new Canvas();
    private final List<String> terminals;
    private final List<String> zones;
    private String gate;
    private String zone;
    private String terminal;
    private boolean walking;

    GateRouteMap(AirportConfiguration airport) {
        terminals = List.copyOf(airport.terminals().keySet());
        zones = List.copyOf(airport.zones().keySet());
        setId("gate-route-map");
        setMinHeight(220);
        setPrefHeight(335);
        setAccessibleText("MIA gate route map");
        getChildren().add(canvas);
    }

    void select(String gate, String zone, String bay, String terminal, boolean walking) {
        this.gate = gate;
        this.zone = zone;
        this.terminal = terminal;
        this.walking = walking;
        setAccessibleText(bay == null ? "MIA gate route map"
                : (gate == null ? "" : "Drive from " + gate + " to ") + "Parking bay " + bay
                        + (walking ? ", then walk to " + terminal : ""));
        draw();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    private void draw() {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        var g = canvas.getGraphicsContext2D();
        g.setTransform(1, 0, 0, 1, 0, 0);
        g.clearRect(0, 0, getWidth(), getHeight());
        double scale = Math.min(getWidth() / WIDTH, getHeight() / HEIGHT);
        g.translate((getWidth() - WIDTH * scale) / 2, (getHeight() - HEIGHT * scale) / 2);
        g.scale(scale, scale);
        g.setTextAlign(TextAlignment.CENTER);
        g.setFill(Color.web("#f7fafc"));
        g.fillRoundRect(1, 1, WIDTH - 2, HEIGHT - 2, 16, 16);
        g.setStroke(Color.web("#b5c6da"));
        g.setLineWidth(1);
        g.strokeRoundRect(1, 1, WIDTH - 2, HEIGHT - 2, 16, 16);

        g.setStroke(Color.web("#a4b8c5"));
        g.setLineWidth(18);
        g.strokeRoundRect(24, 152, 492, 160, 54, 54);
        g.strokeLine(27, 231, 512, 231);
        g.setStroke(Color.WHITE);
        g.setLineWidth(1.5);
        g.setLineDashes(9, 6);
        g.strokeRoundRect(24, 152, 492, 160, 54, 54);
        g.strokeLine(27, 231, 512, 231);
        g.setLineDashes();

        for (int index = 0; index < terminals.size(); index++) {
            String id = terminals.get(index);
            drawTerminal(g, terminalX(index), id, id.equals(terminal));
        }
        g.setFill(Color.web("#dcefeb"));
        g.fillRoundRect(44, 106, 452, 23, 11, 11);
        g.setStroke(Color.web("#88beb8"));
        g.strokeRoundRect(44, 106, 452, 23, 11, 11);
        text(g, "Pedestrian spine", 270, 122, 12, INK);

        int columns = Math.min(5, zones.size());
        double laneWidth = 460.0 / columns;
        double rowHeight = 126.0 / Math.ceilDiv(zones.size(), columns);
        Point2D selectedZone = null;
        for (int index = 0; index < zones.size(); index++) {
            String id = zones.get(index);
            double x = 40 + (index % columns) * laneWidth;
            double y = 170 + (index / columns) * rowHeight;
            boolean chosen = id.equals(zone);
            g.setFill(chosen ? Color.web("#fff0c9") : Color.WHITE);
            g.fillRoundRect(x + 3, y, laneWidth - 6, rowHeight - 16, 13, 13);
            g.setStroke(chosen ? AMBER : Color.web("#adc1d4"));
            g.setLineWidth(chosen ? 2 : 1);
            g.strokeRoundRect(x + 3, y, laneWidth - 6, rowHeight - 16, 13, 13);
            g.setFill(Color.web("#075c63"));
            g.fillRoundRect(x + laneWidth / 2 - 15, y + 10, 30, 25, 8, 8);
            text(g, id, x + laneWidth / 2, y + 28, 15, Color.WHITE);
            if (chosen) {
                selectedZone = new Point2D(x + laneWidth / 2, y);
            }
        }

        double gateX = "G2".equals(gate) ? 432 : 108;
        if (selectedZone != null) {
            double zx = selectedZone.getX();
            double zy = selectedZone.getY();
            double bayX = zx + laneWidth * .30;
            double bayY = zy + rowHeight - 23;
            if (gate != null) {
                double approachX = zx - laneWidth / 2 + 2;
                route(g, AMBER, false, gateX, 312, approachX, 312, approachX, zy + rowHeight - 12,
                        bayX, zy + rowHeight - 12, bayX, bayY);
                g.setFill(AMBER);
                g.fillOval(gateX - 6, 306, 12, 12);
            }
            int terminalIndex = terminals.indexOf(terminal);
            if (walking && terminalIndex >= 0) {
                double tx = terminalX(terminalIndex);
                double pathX = zx + laneWidth / 2 - 1;
                route(g, GREEN, true, bayX, bayY, pathX, bayY, pathX, 135, tx, 135, tx, 99);
            }
            if (gate != null || walking) {
                g.setFill(INK);
                g.fillOval(bayX - 6, bayY - 6, 12, 12);
                g.setStroke(Color.WHITE);
                g.setLineWidth(2);
                g.strokeOval(bayX - 6, bayY - 6, 12, 12);
            }
        }
        gateLabel(g, "G1", 108);
        gateLabel(g, "G2", 432);
    }

    private double terminalX(int index) {
        return 40 + (index + .5) * 460 / terminals.size();
    }

    private static void drawTerminal(GraphicsContext g, double x, String id, boolean selected) {
        g.setStroke(selected ? Color.web("#155bfa") : Color.web("#5d7c98"));
        g.setLineWidth(16);
        g.strokeLine(x, 49, x, 103);
        g.strokeLine(x - 33, 54, x + 33, 95);
        g.strokeLine(x - 33, 95, x + 33, 54);
        g.setStroke(selected ? Color.web("#a8c9ff") : Color.web("#d0dfed"));
        g.setLineWidth(13);
        g.strokeLine(x, 49, x, 100);
        g.strokeLine(x - 31, 55, x + 31, 94);
        g.strokeLine(x - 31, 94, x + 31, 55);
        g.setFill(selected ? Color.web("#dbe9ff") : Color.web("#e9f0f8"));
        g.fillRoundRect(x - 22, 23, 44, 28, 8, 8);
        g.setStroke(selected ? Color.web("#145bfc") : Color.web("#6685a0"));
        g.setLineWidth(1.4);
        g.strokeRoundRect(x - 22, 23, 44, 28, 8, 8);
        text(g, id, x, 42, 15, INK);
    }

    private static void gateLabel(GraphicsContext g, String label, double x) {
        g.setFill(Color.WHITE);
        g.fillRoundRect(x - 19, 324, 38, 22, 6, 6);
        g.setStroke(Color.web("#8ca8be"));
        g.setLineWidth(1);
        g.strokeRoundRect(x - 19, 324, 38, 22, 6, 6);
        text(g, label, x, 339, 13, INK);
    }

    private static void text(GraphicsContext g, String value, double x, double y, int size, Color color) {
        g.setFill(color);
        g.setFont(Font.font("System", FontWeight.BOLD, size));
        g.fillText(value, x, y);
    }

    private static void route(GraphicsContext g, Color color, boolean dashed, double... points) {
        g.setStroke(Color.WHITE);
        g.setLineWidth(8);
        trace(g, points);
        g.setStroke(color);
        g.setLineWidth(4);
        if (dashed) g.setLineDashes(5, 4);
        trace(g, points);
        g.setLineDashes();
        int last = points.length - 2;
        double x = points[last];
        double y = points[last + 1];
        g.setFill(color);
        g.fillPolygon(new double[]{x, x - 6, x + 6}, new double[]{y - 4, y + 7, y + 7}, 3);
    }

    private static void trace(GraphicsContext g, double[] points) {
        g.beginPath();
        g.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) {
            g.lineTo(points[i], points[i + 1]);
        }
        g.stroke();
    }
}
