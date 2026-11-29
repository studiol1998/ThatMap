package jp.nikukiu.thatmap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

final class WorldFolderChooser {
    private final Stage window = new Stage();
    private final Path defaultSaves = defaultSaves();
    private final FolderSettings folderSettings = new FolderSettings();
    private final TextField address = new TextField();
    private final Button up = new Button("上のフォルダへ");
    private final Button confirm = new Button("このワールドを選択する");
    private final Label message = new Label();
    private final ListView<Path> folders = new ListView<>();
    private Path currentFolder;

    WorldFolderChooser(Stage owner, Consumer<Path> onSelected) {
        window.initOwner(owner);
        window.initModality(Modality.WINDOW_MODAL);
        window.setTitle("ワールドのフォルダを選んでください");

        var standard = new Button("標準の保存先");
        standard.setOnAction(event -> navigate(defaultSaves));
        standard.setDisable(defaultSaves == null);
        up.setOnAction(event -> navigate(currentFolder.getParent()));

        var drives = new ComboBox<Path>();
        FileSystems.getDefault().getRootDirectories().forEach(drives.getItems()::add);
        drives.setPromptText("ドライブ");
        drives.setAccessibleText("ドライブ");
        drives.setOnAction(event -> {
            Path drive = drives.getValue();
            if (drive != null) {
                navigate(drive);
                Platform.runLater(() -> drives.setValue(null));
            }
        });

        address.setAccessibleText("フォルダのパス");
        address.setMinWidth(0);
        address.setOnAction(event -> navigateToAddress());
        var go = new Button("移動");
        go.setMinWidth(Region.USE_PREF_SIZE);
        go.setOnAction(event -> navigateToAddress());

        folders.setAccessibleText("サブフォルダ");
        folders.setCellFactory(list -> {
            var cell = new ListCell<Path>() {
                @Override
                protected void updateItem(Path folder, boolean empty) {
                    super.updateItem(folder, empty);
                    setText(empty || folder == null ? null : folder.getFileName().toString());
                }
            };
            cell.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2 && !cell.isEmpty()) {
                    Path folder = cell.getItem();
                    if (!selectWorld(folder, onSelected)) {
                        navigate(folder);
                    }
                }
            });
            return cell;
        });
        folders.setOnKeyPressed(event -> {
            Path selected = folders.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null) {
                navigate(selected);
                event.consume();
            }
        });
        VBox.setVgrow(folders, Priority.ALWAYS);

        message.setWrapText(true);
        confirm.setOnAction(event -> {
            Path selected = folders.getSelectionModel().getSelectedItem();
            Path world = selected == null ? currentFolder : selected;
            if (!selectWorld(world, onSelected)) {
                message.setText("level.dat が見つかりません。ワールドのフォルダを選んでください");
            }
        });
        var cancel = new Button("キャンセル");
        cancel.setCancelButton(true);
        cancel.setOnAction(event -> window.hide());

        var help = new Button("ヘルプ");
        var navigation = new BorderPane();
        navigation.setLeft(new HBox(8, standard, drives, up));
        navigation.setRight(help);
        var location = new GridPane(8, 10);
        location.add(navigation, 0, 0);
        location.add(address, 0, 1);
        location.add(go, 1, 1);
        GridPane.setHgrow(address, Priority.ALWAYS);

        var content = new VBox(10, location, folders, message, new HBox(8, confirm, cancel));
        content.setPadding(new Insets(12));
        window.setScene(new Scene(content, 670, 460));
        window.setOnShown(event -> {
            double frameWidth = window.getWidth() - window.getScene().getWidth();
            window.setMinWidth(Math.ceil(content.minWidth(-1) + frameWidth));
        });
        window.setOnHidden(event -> {
            if (currentFolder != null) {
                folderSettings.save(currentFolder);
            }
        });
    }

    private boolean selectWorld(Path folder, Consumer<Path> onSelected) {
        if (!Files.isRegularFile(folder.resolve("level.dat"))) {
            return false;
        }
        onSelected.accept(folder);
        window.hide();
        return true;
    }

    void show() {
        Path previous = currentFolder == null ? folderSettings.load() : currentFolder;
        if (!navigate(previous) && !navigate(defaultSaves)) {
            if (!navigate(Path.of(System.getProperty("user.home")))) {
                currentFolder = null;
                address.clear();
                folders.getItems().clear();
                up.setDisable(true);
                confirm.setDisable(true);
            }
        }
        window.show();
    }

    private void navigateToAddress() {
        try {
            Path folder = Path.of(address.getText().strip());
            navigate(currentFolder == null ? folder : currentFolder.resolve(folder));
        } catch (InvalidPathException ex) {
            message.setText("フォルダのパスを確認してください");
        }
    }

    private boolean navigate(Path folder) {
        if (folder == null) {
            up.setDisable(true);
            confirm.setDisable(true);
            return false;
        }
        Path destination = folder.toAbsolutePath().normalize();
        List<Path> children;
        try (var entries = Files.list(destination)) {
            children = entries.filter(Files::isDirectory)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString(), String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (IOException | UncheckedIOException | SecurityException ex) {
            message.setText("フォルダにアクセスできません。場所とアクセス権を確認してください");
            return false;
        }

        currentFolder = destination;
        address.setText(destination.toString());
        folders.setItems(FXCollections.observableArrayList(children));
        folders.getSelectionModel().clearSelection();
        up.setDisable(destination.getParent() == null);
        confirm.setDisable(false);
        message.setText("");
        return true;
    }

    private static Path defaultSaves() {
        String appData = System.getenv("APPDATA");
        return appData == null || appData.isBlank() ? null : Path.of(appData, ".minecraft", "saves");
    }
}
