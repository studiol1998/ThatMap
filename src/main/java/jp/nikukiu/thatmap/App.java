package jp.nikukiu.thatmap;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

public class App extends Application {
    @Override
    public void start(Stage stage) {
        var openWorld = new Button("ワールドを開く");
        var worldPath = new Label();
        worldPath.setWrapText(true);
        worldPath.setMaxWidth(Double.MAX_VALUE);
        var chooser = new WorldFolderChooser(stage, path -> worldPath.setText(path.toString()));
        openWorld.setOnAction(event -> chooser.show());

        var exit = new MenuItem("終了");
        exit.setOnAction(event -> Platform.exit());
        var file = new Menu("ファイル", null, exit);
        var help = new Menu("ヘルプ", null, new MenuItem("簡単な説明"), new MenuItem("About"));
        var content = new VBox(12, openWorld, worldPath);
        content.setPadding(new Insets(16));
        stage.setTitle("あれマップ");
        var root = new BorderPane(content);
        root.setTop(new MenuBar(file, help));
        stage.setScene(new Scene(root, 640, 480));
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
