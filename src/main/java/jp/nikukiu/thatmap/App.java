package jp.nikukiu.thatmap;

import java.io.IOException;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import javax.swing.filechooser.FileSystemView;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.Properties;

import javafx.application.Application;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Point2D;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Alert;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextField;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.stage.Stage;
import javafx.stage.Screen;
import javafx.stage.FileChooser;
import javafx.scene.paint.Color;
import jp.nikukiu.thatmap.world.WorldReader;
import jp.nikukiu.thatmap.world.WorldReader.RegionMap;
import jp.nikukiu.thatmap.world.WorldReader.RegionPosition;
import jp.nikukiu.thatmap.world.WorldReader.Surface;
import jp.nikukiu.thatmap.world.WorldReader.WorldMap;

public class App extends Application {
    private static final double INITIAL_REGION_DISPLAY_SIZE = 650;
    private static final int MAX_EXPORT_SIDE = 4096;
    private static final double PLAYER_ICON_SIZE = 40;
    private static final long CACHE_PIXEL_BUDGET = 128L * 1024 * 1024 / Integer.BYTES;
    private static final int CACHE_ENTRY_LIMIT = 8192;
    private final WorldReader reader = new WorldReader();
    private final LinkedHashMap<RegionPosition, WritableImage> regions = new LinkedHashMap<>(32, 0.75f, true);
    private long cachedPixels;
    private WorldMap world;
    private Path worldPath;
    private final HashSet<RegionPosition> staleRegions = new HashSet<>();
    private final HashSet<RegionPosition> failedRegions = new HashSet<>();
    private Task<RegionMap> regionLoading;
    private boolean terrainReadError;
    private double regionDisplaySize = INITIAL_REGION_DISPLAY_SIZE;
    private Point2D mapOffset = Point2D.ZERO;
    private Point2D dragPosition;
    private Point2D zoomAnchor;
    private Point2D cursor;
    private Label cursorCoordinates;
    private Color spawnFlagColor = Color.web("#d63c32");
    private Label pngNotice;
    private PauseTransition pngNoticeTimeout;
    private Image playerIcon;
    private Stage mainStage;
    private java.io.File lastPngDirectory;
    private double normalWidth;
    private double normalHeight;


    @Override
    public void start(Stage stage) {
        mainStage = stage;
        cursorCoordinates = new Label();
        playerIcon = new Image(App.class.getResourceAsStream("/assets/player_icon.png"));
        var openWorld = new MenuItem("ワールドを開く");
        var reloadWorld = new MenuItem("ワールドを再読み込み");
        var exportView = new MenuItem("表示中の地図をPNGに保存…");
        var exportWorld = new MenuItem("地図全体をPNGに保存…");
        exportView.setDisable(true);
        exportWorld.setDisable(true);
        reloadWorld.setDisable(true);
        var jumpToSpawn = new MenuItem("初期スポーンへ移動");
        var jumpToCoordinates = new MenuItem("座標へ移動…");
        jumpToSpawn.setDisable(true);
        jumpToCoordinates.setDisable(true);
        var status = new Label();
        status.setWrapText(true);
        status.setStyle("-fx-background-color: -fx-control-inner-background; -fx-padding: 6 10;");
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        var map = new Canvas();
        map.setAccessibleText("オーバーワールドの地図");
        map.setManaged(false);
        cursorCoordinates.setMouseTransparent(true);
        cursorCoordinates.setStyle("-fx-background-color: rgba(255,255,255,0.92); -fx-padding: 6 10;");
        cursorCoordinates.visibleProperty().bind(cursorCoordinates.textProperty().isNotEmpty());
        StackPane.setAlignment(cursorCoordinates, Pos.TOP_RIGHT);
        StackPane.setMargin(cursorCoordinates, new Insets(8));
        pngNotice = new Label();
        pngNotice.setWrapText(true);
        pngNotice.setStyle(status.getStyle());
        pngNotice.visibleProperty().bind(pngNotice.textProperty().isNotEmpty());
        pngNotice.managedProperty().bind(pngNotice.visibleProperty());
        status.managedProperty().bind(status.visibleProperty());
        pngNoticeTimeout = new PauseTransition(Duration.seconds(3));
        pngNoticeTimeout.setOnFinished(event -> pngNotice.setText(""));
        var messages = new VBox(4, status, pngNotice);
        messages.setAlignment(Pos.BOTTOM_CENTER);
        messages.setFillWidth(false);
        messages.setMouseTransparent(true);
        StackPane.setAlignment(messages, Pos.BOTTOM_CENTER);
        var mapPane = new StackPane(map, messages, cursorCoordinates) {
            @Override
            protected void layoutChildren() {
                super.layoutChildren();
                double width = getWidth();
                double height = getHeight();
                if (map.getWidth() != width || map.getHeight() != height) {
                    map.setWidth(width);
                    map.setHeight(height);
                    drawMap(map, status);
                }
            }
        };
        mapPane.setStyle("-fx-background-color: #e8e6df;");
        map.setOnMouseEntered(event -> trackCursor(map, event.getX(), event.getY()));
        map.setOnMouseMoved(event -> trackCursor(map, event.getX(), event.getY()));
        map.setOnMouseExited(event -> {
            cursor = null;
            cursorCoordinates.setText("");
        });
        map.setOnMousePressed(event -> {
            if (event.getButton() == MouseButton.PRIMARY && world != null) {
                dragPosition = new Point2D(event.getX(), event.getY());
                zoomAnchor = event.isShiftDown() ? dragPosition : null;
            }
        });
        map.setOnMouseDragged(event -> {
            if (dragPosition == null || !event.isPrimaryButtonDown()) {
                return;
            }
            var position = new Point2D(event.getX(), event.getY());
            var movement = position.subtract(dragPosition);
            if (zoomAnchor != null) {
                zoomMap(map, zoomAnchor, Math.pow(1.25, -movement.getY() / 40));
            } else {
                double scale = regionDisplaySize / WorldReader.MAP_SIZE;
                mapOffset = mapOffset.add(movement.multiply(1 / scale));
            }
            dragPosition = position;
            trackCursor(map, event.getX(), event.getY());
            drawMap(map, status);
        });
        map.setOnMouseReleased(event -> {
            if (event.getButton() == MouseButton.PRIMARY) {
                dragPosition = null;
                zoomAnchor = null;
            }
        });


        map.setOnScroll(event -> {
            if (world == null || event.getDeltaY() == 0) {
                return;
            }
            double factor = event.getDeltaY() > 0 ? 1.25 : 0.8;
            zoomMap(map, new Point2D(event.getX(), event.getY()), factor);
            drawMap(map, status);
            event.consume();
        });

        BiConsumer<Path, Boolean> loadWorld = (path, refresh) -> {
            var loading = new Task<WorldMap>() {
                @Override
                protected WorldMap call() throws Exception {
                    return reader.read(path);
                }
            };
            openWorld.setDisable(true);
            reloadWorld.setDisable(true);
            status.setText("ワールドを読み込み中…");
            loading.setOnSucceeded(event -> {
                var result = loading.getValue();
                var previous = world;
                var previousCenter = refresh ? new Point2D(
                        (previous.origin().x() + 0.5) * WorldReader.MAP_SIZE - mapOffset.getX(),
                        (previous.origin().z() + 0.5) * WorldReader.MAP_SIZE - mapOffset.getY()) : null;
                world = result;
                worldPath = path;
                staleRegions.clear();
                failedRegions.clear();
                if (refresh) {
                    staleRegions.addAll(regions.keySet());
                } else {
                    regions.clear();
                    cachedPixels = 0;
                    regionDisplaySize = INITIAL_REGION_DISPLAY_SIZE;
                }
                terrainReadError = result.initialRegion().failedChunks() != 0;
                applyRegion(result.origin(), result.initialRegion());
                if (!refresh || (result.player() != null && !Objects.equals(previous.player(), result.player()))) {
                    centerMap(result.centerX(), result.centerZ());
                } else {
                    centerMap(previousCenter.getX(), previousCenter.getY());
                }
                jumpToSpawn.setDisable(result.spawn() == null);
                jumpToCoordinates.setDisable(false);
                dragPosition = null;
                zoomAnchor = null;
                stage.setTitle("あれマップ — " + result.name());

                status.setText(terrainReadError ? "一部の地形を読み込めませんでした" : "");
                drawMap(map, status);
                openWorld.setDisable(false);
                reloadWorld.setDisable(false);
                exportView.setDisable(false);
                exportWorld.setDisable(false);
            });
            loading.setOnFailed(event -> {
                status.setText(loading.getException().getMessage());
                openWorld.setDisable(false);
                reloadWorld.setDisable(worldPath == null);
            });
            var thread = new Thread(loading, "World reader: " + path.getFileName());
            thread.setDaemon(true);
            thread.start();
        };
        var chooser = new WorldFolderChooser(stage, path -> loadWorld.accept(path, false));
        openWorld.setOnAction(event -> chooser.show());
        reloadWorld.setOnAction(event -> loadWorld.accept(worldPath, true));
        jumpToSpawn.setOnAction(event -> {
            centerMap(world.spawn().x(), world.spawn().z());
            drawMap(map, status);
        });
        jumpToCoordinates.setOnAction(event -> {
            var dialog = new Dialog<Point2D>();
            dialog.initOwner(stage);
            dialog.setTitle("座標へ移動");
            dialog.setHeaderText("X と Z の座標を入力してください。");
            var xField = new TextField();
            var zField = new TextField();
            var xLabel = new Label("X");
            var zLabel = new Label("Z");
            xLabel.setLabelFor(xField);
            zLabel.setLabelFor(zField);
            var fields = new GridPane();
            fields.setHgap(10);
            fields.setVgap(8);
            fields.addRow(0, xLabel, xField);
            fields.addRow(1, zLabel, zField);
            var pane = dialog.getDialogPane();
            pane.setContent(fields);
            pane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            var valid = javafx.beans.binding.Bindings.createBooleanBinding(
                    () -> validJumpCoordinate(xField.getText()) && validJumpCoordinate(zField.getText()),
                    xField.textProperty(), zField.textProperty());
            pane.lookupButton(ButtonType.OK).disableProperty().bind(valid.not());
            dialog.setResultConverter(button -> button == ButtonType.OK
                    ? new Point2D(Double.parseDouble(xField.getText().strip()),
                            Double.parseDouble(zField.getText().strip())) : null);
            dialog.setOnShown(shown -> Platform.runLater(xField::requestFocus));
            dialog.showAndWait().ifPresent(position -> {
                centerMap(position.getX(), position.getY());
                drawMap(map, status);
            });
        });

        var exit = new MenuItem("終了");
        exit.setOnAction(event -> Platform.exit());
        exportView.setOnAction(event -> {
            var file = choosePng(stage, "表示中の地図をPNGに保存", "veiw");
            if (file == null) {
                return;
            }
            var parameters = new SnapshotParameters();
            parameters.setFill(Color.web("#e8e6df"));
            var snapshot = map.snapshot(parameters, null);
            int width = (int) snapshot.getWidth();
            int height = (int) snapshot.getHeight();
            int[] pixels = new int[width * height];
            snapshot.getPixelReader().getPixels(0, 0, width, height,
                    PixelFormat.getIntArgbInstance(), pixels, 0, width);
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, pixels, 0, width);
            savePng(stage, image, file);
        });
        exportWorld.setOnAction(event -> exportWholeMap(stage, exportWorld));
        var file = new Menu("ファイル", null, openWorld, reloadWorld, exportView, exportWorld, exit);
        var help = new Menu("ヘルプ", null, new MenuItem("簡単な説明"), new MenuItem("About"));
        stage.setTitle("あれマップ");
        var root = new BorderPane(mapPane);

        var move = new Menu("移動", null, jumpToSpawn, jumpToCoordinates);
        var flagColors = new Menu("初期スポーン旗の色");
        var flagColorGroup = new ToggleGroup();
        String[] colorNames = {"赤", "オレンジ", "黄", "緑", "青", "紫", "ピンク"};
        String[] colorValues = {"#d63c32", "#e87316", "#f3cf27", "#258044", "#2867d6", "#8249c4", "#ff9bc5"};
        for (int index = 0; index < colorNames.length; index++) {
            var item = new RadioMenuItem(colorNames[index]);
            var color = Color.web(colorValues[index]);
            item.setToggleGroup(flagColorGroup);
            item.setSelected(index == 0);
            item.setOnAction(event -> {
                spawnFlagColor = color;
                drawMap(map, status);
            });
            flagColors.getItems().add(item);
        }
        var view = new Menu("表示", null, flagColors);
        root.setTop(new MenuBar(file, move, view, help));
        var screenBounds = Screen.getPrimary().getVisualBounds();
        stage.setScene(new Scene(root, Math.min(1000, screenBounds.getWidth() * 0.9),
                Math.min(760, screenBounds.getHeight() * 0.9)));
        var windowSettings = loadWindowSettings();
        String savedPngDirectory = windowSettings.getProperty("lastPngDirectory");
        if (savedPngDirectory != null && !savedPngDirectory.isBlank()) {
            lastPngDirectory = new java.io.File(savedPngDirectory);
        }
        double savedWidth = savedDimension(windowSettings, "width");
        double savedHeight = savedDimension(windowSettings, "height");
        if (savedWidth > 0 && savedHeight > 0) {
            stage.setWidth(Math.min(savedWidth, screenBounds.getWidth()));
            stage.setHeight(Math.min(savedHeight, screenBounds.getHeight()));
        }
        stage.show();
        rememberNormalSize();
        stage.widthProperty().addListener((observable, previous, current) -> Platform.runLater(this::rememberNormalSize));
        stage.heightProperty().addListener((observable, previous, current) -> Platform.runLater(this::rememberNormalSize));
        stage.maximizedProperty().addListener((observable, previous, current) -> Platform.runLater(this::rememberNormalSize));
        stage.setMaximized(Boolean.parseBoolean(windowSettings.getProperty("maximized")));
    }

    private java.io.File choosePng(Stage stage, String title, String kind) {
        var chooser = new FileChooser();
        chooser.setTitle(title);
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMdd-HHmmss", Locale.ROOT));
        chooser.setInitialFileName("TheMap_" + kind + "_" + timestamp + ".png");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG 画像", "*.png"));
        if (lastPngDirectory != null && lastPngDirectory.isAbsolute() && lastPngDirectory.isDirectory()) {
            chooser.setInitialDirectory(lastPngDirectory);
            return chooser.showSaveDialog(stage);
        }
        Path documents = FileSystemView.getFileSystemView().getDefaultDirectory().toPath();
        Path directory = documents;
        try {
            directory = Files.createDirectories(documents.resolve("ThatMap"));
        } catch (IOException | SecurityException ex) {
            System.getLogger(App.class.getName()).log(System.Logger.Level.DEBUG,
                    "Could not create the default PNG folder", ex);
        }
        if (Files.isDirectory(directory)) {
            chooser.setInitialDirectory(directory.toFile());
        }
        return chooser.showSaveDialog(stage);
    }

    private void savePng(Stage stage, BufferedImage image, java.io.File file) {
        var saving = new Task<Void>() {
            @Override
            protected Void call() throws IOException {
                if (!ImageIO.write(image, "PNG", file)) {
                    throw new IOException("PNG形式で保存できませんでした。");
                }
                return null;
            }
        };
        saving.setOnSucceeded(event -> {
            lastPngDirectory = file.getAbsoluteFile().getParentFile();
            pngNotice.setText(file.getName() + " を保存しました。");
            pngNoticeTimeout.playFromStart();
        });
        saving.setOnFailed(event -> showExportError(stage, saving.getException()));
        var thread = new Thread(saving, "PNG writer");
        thread.setDaemon(true);
        thread.start();
    }

    private static void showExportError(Stage stage, Throwable error) {
        var alert = new Alert(Alert.AlertType.ERROR, error.getMessage());
        alert.initOwner(stage);
        alert.setHeaderText("地図をPNGに保存できませんでした");
        alert.showAndWait();
    }

    private record WholeMap(BufferedImage image, long blocksX, long blocksZ) {}

    private void exportWholeMap(Stage stage, MenuItem action) {
        var directory = world.regionDirectory();
        var generating = new Task<WholeMap>() {
            @Override
            protected WholeMap call() throws IOException {
                return renderWholeMap(directory);
            }
        };
        action.setDisable(true);
        generating.setOnSucceeded(event -> {
            action.setDisable(false);
            var result = generating.getValue();
            var file = choosePng(stage, "地図全体をPNGに保存（東西 %,d × 南北 %,d ブロック / %,d × %,d px）"
                    .formatted(result.blocksX(), result.blocksZ(), result.image().getWidth(), result.image().getHeight()),
                    "full");
            if (file != null) {
                savePng(stage, result.image(), file);
            }
        });
        generating.setOnFailed(event -> {
            action.setDisable(false);
            showExportError(stage, generating.getException());
        });
        var thread = new Thread(generating, "Whole map renderer");
        thread.setDaemon(true);
        thread.start();
    }

    private WholeMap renderWholeMap(Path directory) throws IOException {
        var pattern = java.util.regex.Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
        var positions = new java.util.ArrayList<RegionPosition>();
        try (var files = Files.newDirectoryStream(directory, "*.mca")) {
            for (Path file : files) {
                var matcher = pattern.matcher(file.getFileName().toString());
                if (matcher.matches()) {
                    positions.add(new RegionPosition(Integer.parseInt(matcher.group(1)),
                            Integer.parseInt(matcher.group(2))));
                }
            }
        }
        int side = WorldReader.MAP_SIZE;
        long minX = Long.MAX_VALUE, minZ = Long.MAX_VALUE;
        long maxX = Long.MIN_VALUE, maxZ = Long.MIN_VALUE;
        for (var position : positions) {
            var surface = readExportSurface(directory, position);
            if (surface == null) {
                continue;
            }
            for (int index = 0; index < surface.length; index++) {
                if (surface[index] != null && surface[index] != Surface.EMPTY) {
                    long x = (long) position.x() * side + index % side;
                    long z = (long) position.z() * side + index / side;
                    minX = Math.min(minX, x);
                    minZ = Math.min(minZ, z);
                    maxX = Math.max(maxX, x);
                    maxZ = Math.max(maxZ, z);
                }
            }
        }
        if (minX == Long.MAX_VALUE) {
            throw new IOException("保存できる地形が見つかりませんでした。");
        }
        long blocksX = maxX - minX + 1;
        long blocksZ = maxZ - minZ + 1;
        double scale = Math.min(1, MAX_EXPORT_SIDE / (double) Math.max(blocksX, blocksZ));
        int width = Math.max(1, (int) Math.ceil(blocksX * scale));
        int height = Math.max(1, (int) Math.ceil(blocksZ * scale));
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(mapColor(null)));
            graphics.fillRect(0, 0, width, height);
            for (var position : positions) {
                long left = (long) position.x() * side - minX;
                long top = (long) position.z() * side - minZ;
                int startX = Math.max(0, (int) Math.ceil(left * scale));
                int startZ = Math.max(0, (int) Math.ceil(top * scale));
                int endX = Math.min(width, (int) Math.ceil((left + side) * scale));
                int endZ = Math.min(height, (int) Math.ceil((top + side) * scale));
                if (startX >= endX || startZ >= endZ) {
                    continue;
                }
                var surface = readExportSurface(directory, position);
                if (surface == null) {
                    continue;
                }
                for (int z = startZ; z < endZ; z++) {
                    int sourceZ = Math.clamp((int) Math.floor(z / scale - top), 0, side - 1);
                    for (int x = startX; x < endX; x++) {
                        int sourceX = Math.clamp((int) Math.floor(x / scale - left), 0, side - 1);
                        image.setRGB(x, z, mapColor(surface[sourceZ * side + sourceX]));
                    }
                }
            }
        } finally {
            graphics.dispose();
        }
        return new WholeMap(image, blocksX, blocksZ);
    }

    private Surface[] readExportSurface(Path directory, RegionPosition position) throws IOException {
        var region = reader.readRegion(directory, position);
        if (region.failedChunks() > 0) {
            throw new IOException("一部の地形を読み込めませんでした（リージョン %d, %d）。"
                    .formatted(position.x(), position.z()));
        }
        return region.surface();
    }

    private void rememberNormalSize() {
        if (!mainStage.isMaximized() && !mainStage.isIconified() && !mainStage.isFullScreen()) {
            normalWidth = mainStage.getWidth();
            normalHeight = mainStage.getHeight();
        }
    }

    @Override
    public void stop() {
        if (mainStage == null || normalWidth <= 0 || normalHeight <= 0) {
            return;
        }
        rememberNormalSize();
        var properties = new Properties();
        properties.setProperty("width", Double.toString(normalWidth));
        properties.setProperty("height", Double.toString(normalHeight));
        properties.setProperty("maximized", Boolean.toString(mainStage.isMaximized()));
        if (lastPngDirectory != null) {
            properties.setProperty("lastPngDirectory", lastPngDirectory.getAbsolutePath());
        }
        Path path = windowSettingsPath();
        try {
            Files.createDirectories(path.getParent());
            try (var output = Files.newBufferedWriter(path)) {
                properties.store(output, null);
            }
        } catch (IOException | SecurityException ex) {
            System.getLogger(App.class.getName()).log(System.Logger.Level.WARNING, "Could not save window size", ex);
        }
    }

    private static Properties loadWindowSettings() {
        var properties = new Properties();
        try (var input = Files.newBufferedReader(windowSettingsPath())) {
            properties.load(input);
            return properties;
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            return new Properties();
        }
    }

    private static double savedDimension(Properties properties, String key) {
        try {
            double value = Double.parseDouble(properties.getProperty(key, ""));
            return Double.isFinite(value) && value > 0 ? value : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static Path windowSettingsPath() {
        String local = System.getenv("LOCALAPPDATA");
        Path directory = local == null || local.isBlank()
                ? Path.of(System.getProperty("user.home"), ".thatmap") : Path.of(local, "ThatMap");
        return directory.resolve("window-settings.properties");
    }

    private static boolean validJumpCoordinate(String text) {
        try {
            double coordinate = Double.parseDouble(text.strip());
            return coordinate >= -30_000_000 && coordinate <= 30_000_000;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private void centerMap(double x, double z) {
        mapOffset = new Point2D(
                (world.origin().x() + 0.5) * WorldReader.MAP_SIZE - x,
                (world.origin().z() + 0.5) * WorldReader.MAP_SIZE - z);
    }

    private void zoomMap(Canvas canvas, Point2D anchor, double factor) {
        double nextSize = Math.clamp(regionDisplaySize * factor, INITIAL_REGION_DISPLAY_SIZE * 0.1,
                INITIAL_REGION_DISPLAY_SIZE * 20);
        var anchorFromCenter = anchor.subtract(canvas.getWidth() / 2, canvas.getHeight() / 2);
        double offsetFactor = WorldReader.MAP_SIZE * (1 / nextSize - 1 / regionDisplaySize);
        mapOffset = mapOffset.add(anchorFromCenter.multiply(offsetFactor));
        regionDisplaySize = nextSize;
    }

    private void trackCursor(Canvas canvas, double x, double y) {
        cursor = new Point2D(x, y);
        updateCursorCoordinates(canvas);
    }

    private void updateCursorCoordinates(Canvas canvas) {
        if (world == null || cursor == null || !canvas.contains(cursor)) {
            cursorCoordinates.setText("");
            return;
        }
        double blocksPerPixel = WorldReader.MAP_SIZE / regionDisplaySize;
        double x = (world.origin().x() + 0.5) * WorldReader.MAP_SIZE - mapOffset.getX()
                + (cursor.getX() - canvas.getWidth() / 2) * blocksPerPixel;
        double z = (world.origin().z() + 0.5) * WorldReader.MAP_SIZE - mapOffset.getY()
                + (cursor.getY() - canvas.getHeight() / 2) * blocksPerPixel;
        cursorCoordinates.setText("X  " + (long) Math.floor(x) + "\nZ  " + (long) Math.floor(z));
    }

    private void drawMap(Canvas canvas, Label status) {
        updateCursorCoordinates(canvas);
        var graphics = canvas.getGraphicsContext2D();
        double width = canvas.getWidth();
        double height = canvas.getHeight();
        graphics.clearRect(0, 0, width, height);
        if (world == null || width <= 0 || height <= 0) {
            return;
        }

        double size = regionDisplaySize;
        double scale = size / WorldReader.MAP_SIZE;
        double x = (width - size) / 2 + mapOffset.getX() * scale;
        double y = (height - size) / 2 + mapOffset.getY() * scale;
        graphics.setImageSmoothing(false);
        int requiredImageSize = imageSize(size);
        int firstRow = (int) Math.floor(-y / size);
        int lastRow = (int) Math.ceil((height - y) / size);
        int firstColumn = (int) Math.floor(-x / size);
        int lastColumn = (int) Math.ceil((width - x) / size);
        var origin = world.origin();
        RegionPosition next = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (int row = firstRow; row < lastRow; row++) {
            for (int column = firstColumn; column < lastColumn; column++) {
                var position = new RegionPosition(origin.x() + column, origin.z() + row);
                double left = x + column * size;
                double top = y + row * size;
                var image = regions.get(position);
                if (image != null) {
                    double visibleLeft = Math.max(0, left);
                    double visibleTop = Math.max(0, top);
                    double visibleWidth = Math.min(width, left + size) - visibleLeft;
                    double visibleHeight = Math.min(height, top + size) - visibleTop;
                    double pixelsPerScreenUnit = image.getWidth() / size;
                    graphics.drawImage(image,
                            (visibleLeft - left) * pixelsPerScreenUnit,
                            (visibleTop - top) * pixelsPerScreenUnit,
                            visibleWidth * pixelsPerScreenUnit, visibleHeight * pixelsPerScreenUnit,
                            visibleLeft, visibleTop, visibleWidth, visibleHeight);
                }
                boolean needsImage = image == null ? !regions.containsKey(position) : image.getWidth() < requiredImageSize;
                if (!failedRegions.contains(position) && (needsImage || staleRegions.contains(position))) {
                    double distance = Math.hypot(left + size / 2 - width / 2, top + size / 2 - height / 2);
                    if (distance < nearest) {
                        nearest = distance;
                        next = position;
                    }
                }
            }
        }
        var oldest = regions.entrySet().iterator();
        while ((cachedPixels > CACHE_PIXEL_BUDGET || regions.size() > CACHE_ENTRY_LIMIT) && oldest.hasNext()) {
            var entry = oldest.next();
            int column = entry.getKey().x() - origin.x();
            int row = entry.getKey().z() - origin.z();
            if (column >= firstColumn && column < lastColumn && row >= firstRow && row < lastRow) {
                break;
            }
            cachedPixels -= pixelCount(entry.getValue());
            staleRegions.remove(entry.getKey());
            failedRegions.remove(entry.getKey());
            oldest.remove();
        }
        if (world.player() != null) {
            double playerX = x + (world.player().x() - (double) origin.x() * WorldReader.MAP_SIZE) * scale;
            double playerY = y + (world.player().z() - (double) origin.z() * WorldReader.MAP_SIZE) * scale;
            double halfIconSize = PLAYER_ICON_SIZE / 2;
            graphics.drawImage(playerIcon, playerX - halfIconSize, playerY - halfIconSize,
                    PLAYER_ICON_SIZE, PLAYER_ICON_SIZE);
        }
        if (world.spawn() != null) {
            double flagX = x + (world.spawn().x() - (double) origin.x() * WorldReader.MAP_SIZE) * scale;
            double flagY = y + (world.spawn().z() - (double) origin.z() * WorldReader.MAP_SIZE) * scale;
            graphics.save();
            graphics.setStroke(Color.WHITE);
            graphics.setLineWidth(4);
            graphics.strokeLine(flagX, flagY, flagX, flagY - 30);
            graphics.setStroke(Color.web("#32251d"));
            graphics.setLineWidth(2);
            graphics.strokeLine(flagX, flagY, flagX, flagY - 30);
            double[] flagXs = {flagX, flagX + 22, flagX};
            double[] flagYs = {flagY - 30, flagY - 23, flagY - 16};
            graphics.setFill(spawnFlagColor);
            graphics.fillPolygon(flagXs, flagYs, flagXs.length);
            graphics.setStroke(Color.WHITE);
            graphics.setLineWidth(1.5);
            graphics.strokePolygon(flagXs, flagYs, flagXs.length);
            graphics.restore();
        }
        if (next != null && regionLoading == null) {
            loadRegion(canvas, status, world, next);
        }
    }

    private void loadRegion(Canvas canvas, Label status, WorldMap requestedWorld, RegionPosition position) {
        var loading = new Task<RegionMap>() {
            @Override
            protected RegionMap call() throws Exception {
                return reader.readRegion(requestedWorld.regionDirectory(), position);
            }
        };
        loading.setOnSucceeded(event -> finishRegion(canvas, status, requestedWorld, position, loading.getValue()));
        loading.setOnFailed(event -> finishRegion(canvas, status, requestedWorld, position, new RegionMap(null, 1)));
        regionLoading = loading;
        var thread = new Thread(loading, "Region reader");
        thread.setDaemon(true);
        thread.start();
    }

    private void finishRegion(Canvas canvas, Label status, WorldMap requestedWorld, RegionPosition position,
                              RegionMap result) {
        regionLoading = null;
        if (world == requestedWorld) {
            applyRegion(position, result);
            if (result.failedChunks() != 0 && !terrainReadError) {
                terrainReadError = true;
                if (status.getText().isEmpty()) {
                    status.setText("一部の地形を読み込めませんでした");
                }
            }
        }
        drawMap(canvas, status);
    }

    private void applyRegion(RegionPosition position, RegionMap result) {
        staleRegions.remove(position);
        if (result.failedChunks() != 0) {
            failedRegions.add(position);
            if (regions.get(position) != null) {
                return;
            }
        }
        int size = imageSize(regionDisplaySize);
        var image = result.surface() == null ? null : createMapImage(result.surface(), size);
        var previous = regions.put(position, image);
        cachedPixels += pixelCount(image) - pixelCount(previous);
    }

    private static long pixelCount(WritableImage image) {
        return image == null ? 0 : (long) image.getWidth() * (long) image.getHeight();
    }

    private static int imageSize(double displaySize) {
        if (displaySize <= 128) {
            return 128;
        }
        return displaySize <= 256 ? 256 : WorldReader.MAP_SIZE;
    }

    private static WritableImage createMapImage(Surface[] surface, int size) {
        var pixels = new int[size * size];
        int stride = WorldReader.MAP_SIZE / size;
        for (int index = 0; index < pixels.length; index++) {
            int x = index % size * stride;
            int z = index / size * stride;
            Surface block = surface[z * WorldReader.MAP_SIZE + x];
            pixels[index] = mapColor(block);
        }
        var image = new WritableImage(size, size);
        image.getPixelWriter().setPixels(0, 0, size, size, PixelFormat.getIntArgbInstance(), pixels, 0, size);
        return image;
    }

    private static int mapColor(Surface block) {
        return block == null ? 0xffe8e6df : switch (block) {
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

    public static void main(String[] args) {
        launch(args);
    }
}
