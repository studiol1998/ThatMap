package jp.nikukiu.thatmap;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.PixelFormat;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import jp.nikukiu.thatmap.world.WorldReader;
import jp.nikukiu.thatmap.world.WorldReader.Surface;
import jp.nikukiu.thatmap.world.WorldReader.WorldMap;

public class App extends Application {
    @Override
    public void start(Stage stage) {
        var openWorld = new Button("ワールドを開く");
        var worldPath = new Label();
        worldPath.setWrapText(true);
        worldPath.setMaxWidth(Double.MAX_VALUE);
        var worldName = new Label();
        var status = new Label();
        status.setWrapText(true);
        var map = new Canvas(WorldReader.MAP_SIZE, WorldReader.MAP_SIZE);
        map.setAccessibleText("オーバーワールドの地図");
        var mapPane = new ScrollPane(map);
        mapPane.setVisible(false);
        mapPane.managedProperty().bind(mapPane.visibleProperty());
        VBox.setVgrow(mapPane, Priority.ALWAYS);
        var chooser = new WorldFolderChooser(stage, path -> {
            var loading = new Task<WorldMap>() {
                @Override
                protected WorldMap call() throws Exception {
                    return new WorldReader().read(path);
                }
            };
            openWorld.setDisable(true);
            status.setText("ワールドを読み込み中…");
            loading.setOnSucceeded(event -> {
                var result = loading.getValue();
                drawMap(map, result.surface());
                worldName.setText(result.name());
                worldPath.setText(path.toString());
                mapPane.setVisible(true);
                status.setText(result.failedChunks() == 0 ? "" : "一部の地形を読み込めませんでした");
                openWorld.setDisable(false);
            });
            loading.setOnFailed(event -> {
                status.setText(loading.getException().getMessage());
                openWorld.setDisable(false);
            });
            var thread = new Thread(loading, "World reader: " + path.getFileName());
            thread.setDaemon(true);
            thread.start();
        });
        openWorld.setOnAction(event -> chooser.show());

        var exit = new MenuItem("終了");
        exit.setOnAction(event -> Platform.exit());
        var file = new Menu("ファイル", null, exit);
        var help = new Menu("ヘルプ", null, new MenuItem("簡単な説明"), new MenuItem("About"));
        var content = new VBox(8, openWorld, worldName, worldPath, status, mapPane);
        content.setPadding(new Insets(16));
        stage.setTitle("あれマップ");
        var root = new BorderPane(content);
        root.setTop(new MenuBar(file, help));
        stage.setScene(new Scene(root, 650, 680));
        stage.show();
    }

    private static void drawMap(Canvas canvas, Surface[] surface) {
        var pixels = new int[surface.length];
        for (int index = 0; index < surface.length; index++) {
            Surface block = surface[index];
            pixels[index] = block == null ? 0xffe8e6df : switch (block) {
                case EMPTY -> 0xffe8e6df;
                case WATER -> 0xff426fac;
                case GRASS -> 0xff78a652;
                case DIRT -> 0xff956f4b;
                case STONE -> 0xff8c8c88;
                case SAND -> 0xffdcca8c;
                case LEAVES -> 0xff416b38;
                case OTHER -> 0xffa08a70;
            };
        }
        int size = WorldReader.MAP_SIZE;
        canvas.getGraphicsContext2D().getPixelWriter()
                .setPixels(0, 0, size, size, PixelFormat.getIntArgbInstance(), pixels, 0, size);
    }

    public static void main(String[] args) {
        launch(args);
    }
}
