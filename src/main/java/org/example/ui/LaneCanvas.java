/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.ui;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javafx.geometry.BoundingBox;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import org.example.model.ParkingLane;
import org.example.model.ParkingSpot.SpotStatus;

final class LaneCanvas extends Canvas {
    private static final int MIN_WIDTH = 320;
    private static final int BAY_WIDTH = 76;
    private static final int BAY_HEIGHT = 54;
    private static final int PADDING = 12;
    private static final Color INK = Color.web("#17253c");
    private static final Color COBALT = Color.web("#2458dc");
    private static final Color GREEN = Color.web("#13864d");
    private static final Color AMBER = Color.web("#e8a52b");
    private static final Color RED = Color.web("#d8464c");
    private static final Color PENDING = Color.web("#28af54");

    private final Map<String, BoundingBox> positions = new HashMap<>();
    private List<ParkingLane> lanes = List.of();
    private Map<String, SpotStatus> statuses = Map.of();
    private String search = "";
    private String selected;
    private Map<String, Long> closures = Map.of();
    private boolean pulse;
    private boolean hasReservations;

    private java.util.function.Function<String, String> spotTooltip = id -> id;
    private final javafx.scene.control.Tooltip tooltip = new javafx.scene.control.Tooltip();

    void setSpotTooltip(java.util.function.Function<String, String> provider) {
        spotTooltip = provider;
    }

    LaneCanvas(Consumer<String> chooseSpot) {
        super(850, 200);
        setFocusTraversable(true);

        tooltip.setShowDelay(javafx.util.Duration.millis(250));
        javafx.scene.control.Tooltip.install(this, tooltip);

        setOnMouseMoved(event -> {
            var id = positions.entrySet().stream()
                    .filter(e -> e.getValue().contains(event.getX(), event.getY()))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);

            tooltip.setText(id == null ? "" : spotTooltip.apply(id));

            if (id == null) tooltip.hide();
        });

        setOnMouseExited(event -> tooltip.hide());
        setOnMouseClicked(event -> positions.entrySet().stream()
                .filter(entry -> entry.getValue().contains(event.getX(), event.getY()))
                .findFirst()
                .ifPresent(entry -> chooseSpot.accept(entry.getKey())));
        setOnKeyPressed(event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER && positions.size() == 1) {
                chooseSpot.accept(positions.keySet().iterator().next());
            }
        });
    }

    BoundingBox spotBounds(String id) {
        return positions.get(id);
    }

    void viewportWidth(double width) {
        double nextWidth = Math.max(MIN_WIDTH, Math.floor(width - 1));
        if (getWidth() != nextWidth) {
            setWidth(nextWidth);
            redraw();
        }
    }

    void show(List<ParkingLane> lanes, Map<String, SpotStatus> statuses, String search, String selected, Map<String, Long> closures) {
        this.lanes = lanes;
        this.statuses = statuses;
        this.search = search.strip().toUpperCase(Locale.ROOT);
        this.selected = selected;
        this.closures = closures;
        redraw();
    }

    void pulse() {
        if (hasReservations) {
            pulse = !pulse;
            redraw();
        }
    }

    private void redraw() {
        int columns = Math.max(1, ((int) getWidth() - 2 * PADDING) / BAY_WIDTH);
        var visible = lanes.stream()
                .map(lane -> new VisibleLane(lane, lane.spotIds().stream().filter(id -> search.isEmpty() || id.toUpperCase(Locale.ROOT).contains(search)).toList()))
                .filter(lane -> !lane.spots().isEmpty())
                .toList();

        int height = PADDING + visible.stream().mapToInt(lane -> 54 + Math.ceilDiv(lane.spots().size(), columns) * BAY_HEIGHT).sum();
        double nextHeight = Math.max(120, height);
        if (getHeight() != nextHeight) {
            setHeight(nextHeight);
        }

        var graphics = getGraphicsContext2D();
        graphics.clearRect(0, 0, getWidth(), getHeight());

        positions.clear();
        hasReservations = false;

        if (visible.isEmpty()) {
            graphics.setFill(INK);
            graphics.setFont(Font.font(13));
            graphics.fillText("No parking spaces match this filter.", 18, 40);
            return;
        }

        int top = PADDING;

        for (var row : visible) {
            int rows = Math.ceilDiv(row.spots().size(), columns);
            int sectionHeight = 42 + rows * BAY_HEIGHT;
            graphics.setFill(Color.WHITE);
            graphics.fillRoundRect(6, top, getWidth() - 12, sectionHeight, 12, 12);
            graphics.setStroke(Color.web("#dce5ef"));
            graphics.strokeRoundRect(6.5, top + 0.5,
                    getWidth() - 13, sectionHeight, 12, 12);

            drawLane(graphics, row.lane(), top);
            for (int index = 0; index < row.spots().size(); index++) {
                String spot = row.spots().get(index);
                double x = PADDING + (index % columns) * BAY_WIDTH;
                double y = top + 34 + (index / columns) * BAY_HEIGHT;
                drawSpot(graphics, spot, x, y);
                positions.put(spot, new BoundingBox(x, y, BAY_WIDTH - 7, BAY_HEIGHT - 8));
            }

            top += sectionHeight + 12;
        }
    }

    private void drawLane(GraphicsContext graphics, ParkingLane lane, int top) {
        int pressure = 0;

        for (String spotId : lane.spotIds()) {
            SpotStatus status = statuses.get(spotId);
            pressure += status == SpotStatus.PENDING ? 2
                    : status == SpotStatus.OCCUPIED
                    || status == SpotStatus.UNAUTHORIZED
                    || status == SpotStatus.OVERTIME ? 1 : 0;
        }

        double ratio = pressure / (2.0 * lane.spotIds().size());
        String traffic = ratio >= 0.70 ? "High traffic" : ratio >= 0.40 ? "Moderate traffic" : "Low traffic";
        Color laneColor = ratio >= 0.70 ? RED : ratio >= 0.40 ? AMBER : GREEN;
        if (closures.containsKey(lane.laneId())) {
            traffic = "Closed to new arrivals";
            laneColor = RED;
        }

        graphics.setFill(INK);
        graphics.setFont(Font.font("System", FontWeight.BOLD, 12));
        graphics.fillText(lane.laneId() + "  ·  " + traffic, PADDING + 7, top + 22, 200);
        graphics.setFill(laneColor);
        graphics.fillRoundRect(219, top + 12, getWidth() - 243, 12, 9, 9);
        graphics.setStroke(Color.WHITE);
        graphics.setLineDashes(8, 6);
        graphics.strokeLine(226, top + 18, getWidth() - 32, top + 18);
        graphics.setLineDashes();
    }

    private void drawSpot(GraphicsContext graphics, String spot, double x, double y) {
        SpotStatus status = statuses.getOrDefault(spot, SpotStatus.UNAVAILABLE);
        float width = BAY_WIDTH - 7;
        float height = BAY_HEIGHT - 8;
        Color fill = switch (status) {
            case AVAILABLE -> Color.web("#edf0f4");
            case PENDING -> pulse
                    ? Color.web("#b6f2bf")
                    : Color.web("#e6f8e8");
            case BOOKED -> Color.web("#d9e5ff");
            case OCCUPIED -> GREEN;
            case UNAUTHORIZED -> Color.web("#d8464c");
            case OVERTIME -> Color.web("#e89722");
            case UNAVAILABLE -> Color.web("#181d25");
        };

        graphics.setFill(fill);
        graphics.fillRoundRect(x, y, width, height, 8, 8);

        graphics.setStroke(status == SpotStatus.PENDING ? PENDING : Color.web("#c9d2df"));
        graphics.setLineWidth(status == SpotStatus.PENDING ? 1.7 : 1);

        if (status == SpotStatus.PENDING) {
            hasReservations = true;
            graphics.setLineDashes(4, 3);
        }

        graphics.strokeRoundRect(x + .5, y + .5, width - 1, height - 1, 8, 8);

        graphics.setLineDashes();

        if (spot.equals(selected)) {
            graphics.setStroke(COBALT);
            graphics.setLineWidth(2);
            graphics.strokeRoundRect(x - 1, y - 1, width + 2, height + 2, 9, 9);
        }

        graphics.setLineWidth(1);

        boolean hasVehicle = status == SpotStatus.OCCUPIED
                || status == SpotStatus.UNAUTHORIZED
                || status == SpotStatus.OVERTIME;

        boolean dark = status == SpotStatus.OCCUPIED
                || status == SpotStatus.UNAUTHORIZED
                || status == SpotStatus.UNAVAILABLE;

        graphics.setFill(dark ? Color.WHITE : INK);
        graphics.setFont(Font.font("System", FontWeight.BOLD, 8.5));
        graphics.fillText(spot, x + 4, y + 13, width - 8);

        double center = x + width / 2;

        if (hasVehicle) {
            graphics.fillRoundRect(center - 7, y + 19, 14, 21, 5, 5);
            graphics.setFill(GREEN);
            graphics.fillRoundRect(center - 4, y + 23, 8, 5, 2, 2);
            graphics.fillRoundRect(center - 4, y + 32, 8, 4, 2, 2);

        } else if (status == SpotStatus.UNAVAILABLE) {
            graphics.setStroke(Color.WHITE);

            graphics.strokeArc(center - 4, y + 20, 8, 10, 0, 180, javafx.scene.shape.ArcType.OPEN);
            graphics.fillRoundRect(center - 6, y + 26, 12, 10, 2, 2);
        }
    }

    private record VisibleLane(ParkingLane lane, List<String> spots) {
    }
}