package org.example.ui;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public final class OperationsView {
    private OperationsView() { }

    public static VBox section(String title, Node content) {
        var heading = new Label(title);
        heading.getStyleClass().add("gate-section-title");
        heading.setMaxWidth(Double.MAX_VALUE);
        var section = new VBox(heading, content);
        section.getStyleClass().add("gate-section");
        VBox.setVgrow(content, Priority.ALWAYS);
        return section;
    }

    public static ScrollPane scroll(Node content) {
        var view = new ScrollPane(content);
        view.setFitToWidth(true);
        view.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        view.getStyleClass().add("gate-journey-scroll");
        return view;
    }
}
