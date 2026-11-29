package jp.nikukiu.thatmap;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

public class App extends Application {
    @Override
    public void start(Stage stage) {
        stage.setTitle("あれマップ");
        stage.setScene(new Scene(new StackPane(), 640, 480));
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
