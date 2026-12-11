package app.vineflower;

import java.io.File;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.zip.ZipInputStream;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.jar.JarFile;
import java.util.zip.ZipException;
import java.util.Locale;

import org.jetbrains.java.decompiler.api.Decompiler;
import org.jetbrains.java.decompiler.main.decompiler.DirectoryResultSaver;

import javafx.application.Application;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToolBar;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

public class Main extends Application {

    private static final int MAX_NESTED_JAR_DEPTH = 12;

    private final TreeView<String> tree =
            new TreeView<>(new TreeItem<>("Selected File"));
    private final JavaCodeArea preview = new JavaCodeArea();
    private final Label status = new Label("Open a JAR or CLASS file, then select an item in the tree on the left.");
    private final ProgressIndicator progress = new ProgressIndicator();
    private final TextField classSearch = new TextField();
    private final Set<TreeItem<String>> searchHighlights = new HashSet<>();

    // TreeItem -> 디컴파일 결과 안에서 찾을 Java 상대 경로
    private final Map<TreeItem<String>, String> classPaths =
            new IdentityHashMap<>();
    // JAR 안의 일반 텍스트 파일은 디컴파일하지 않고 원본 엔트리에서 읽습니다.
    private final Map<TreeItem<String>, ArchiveTextRef> textPaths =
            new IdentityHashMap<>();
    // 트리의 실제 파일 항목을 JAR 내부 원본 엔트리와 연결합니다(외부 드래그 복사용).
    private final Map<TreeItem<String>, ArchiveTextRef> archiveFiles =
            new IdentityHashMap<>();

    private record ArchiveTextRef(List<String> nestedJars, String entryName) {}

    private File selectedFile;
    private Stage stage;
    private Path previewCacheDir;
    private boolean previewCacheReady;
    private boolean previewTaskRunning;
    private Task<Path> previewTask;
    // 파일을 바꾸는 동안 이전 비동기 작업이 끝나도 새 화면을 덮어쓰지 않도록 합니다.
    private long selectionGeneration;
    private boolean darkMode = false;
    private String sceneStylesheet;
    // 선택한 파일의 요약 정보를 백그라운드에서 계산합니다.
    private final Label infoJarName = new Label("File Name: -");
    private final Label infoSignature = new Label("Digital Signature: -");
    private final Label infoClassCount = new Label("CLASS Count: -");
    private final Label infoJarSize = new Label("JAR Size: -");
    private final Label infoZipEstimate = new Label("Estimated ZIP Size: -");
    private final Label infoHint = new Label("Information will appear when you open a JAR or CLASS file.");
    private Task<Void> metadataTask;


    @Override
    public void start(Stage stage) {
        this.stage = stage;
        stage.setTitle("Vineflower Decompiler-1.0.0");
        stage.setMinWidth(980);
        stage.setMinHeight(640);

        Button openJar = new Button("Open JAR");
        Button openClass = new Button("Open CLASS");
        Button decompile = new Button("Decompile All → ZIP");
        classSearch.setPromptText("Search CLASS names...");
        classSearch.setPrefWidth(240);
        classSearch.setOnAction(e -> searchClass());
        Button searchButton = new Button("Search");
        searchButton.setOnAction(e -> searchClass());
        Button clearSearch = new Button("Clear Search");
        clearSearch.setOnAction(e -> {
            classSearch.clear();
            searchHighlights.clear();
            tree.refresh();
            status.setText("Search has been cleared.");
        });
        Button copyPreview = new Button("Copy Preview");
        copyPreview.setOnAction(e -> {
            String text = preview.getText();
            if (text == null || text.isEmpty()) {
                status.setText("There is nothing to copy.");
                return;
            }
            ClipboardContent content = new ClipboardContent();
            content.putString(text);
            Clipboard.getSystemClipboard().setContent(content);
            status.setText("Preview copied to clipboard.");
        });

        openJar.setOnAction(e -> chooseFile("JAR File", "*.jar", false));
        openClass.setOnAction(e -> chooseFile("CLASS File", "*.class", true));
        decompile.setOnAction(e -> decompileAll());

        ToolBar toolbar = new ToolBar(
                openJar, openClass, new Separator(), decompile,
                new Separator(), classSearch, searchButton, clearSearch,
                new Separator(), copyPreview);

        tree.setShowRoot(true);
        tree.setPrefWidth(310);
        tree.setCellFactory(view -> new TreeCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setStyle("");
                } else {
                    setText(item);
                    TreeItem<String> node = getTreeItem();
                    getStyleClass().remove("search-hit");
                    if (node != null && searchHighlights.contains(node)) {
                        getStyleClass().add("search-hit");
                    }
                }
            }

            {
                setOnMouseClicked(event -> {
                    if (event.getClickCount() == 2) {
                        TreeItem<String> node = getTreeItem();
                        if (node != null && isExternalOpenFile(node)) {
                            openExternalFile(node);
                            event.consume();
                        }
                    }
                });
                setOnDragDetected(event -> {
                    TreeItem<String> item = getTreeItem();
                    if (item == null || getText() == null) return;
                    try {
                        Path fileToDrag = materializeForDrag(item);
                        if (fileToDrag == null) return;
                        Dragboard dragboard = startDragAndDrop(TransferMode.COPY);
                        ClipboardContent content = new ClipboardContent();
                        content.putFiles(List.of(fileToDrag.toFile()));
                        dragboard.setContent(content);
                        event.consume();
                    } catch (Exception ex) {
                        status.setText("Failed to prepare file for dragging: " + ex.getMessage());
                    }
                });
            }
        });
        tree.getSelectionModel().selectedItemProperty().addListener(
                (obs, oldItem, selectedItem) -> {
                    if (selectedItem == null) return;
                    String javaPath = classPaths.get(selectedItem);
                    if (javaPath != null) {
                        showClassSource(javaPath);
                        return;
                    }
                    ArchiveTextRef textRef = textPaths.get(selectedItem);
                    if (textRef != null) {
                        showArchiveText(textRef);
                        return;
                    }

                    // JAR 내부 이미지는 임시 파일로 추출한 뒤 OS 기본 이미지 뷰어로 엽니다.
                    if (isPreviewableImage(selectedItem.getValue())) {
                        showArchiveImage(selectedItem);
                    }
                });

        var css = getClass().getResource("app.css");
        if (css != null) sceneStylesheet = css.toExternalForm();

        VBox metadataPanel = new VBox(7,
                new Label("JAR Information"),
                infoJarName, infoSignature, infoClassCount,
                infoJarSize, infoZipEstimate, infoHint);
        metadataPanel.setPadding(new Insets(12, 10, 12, 10));
        metadataPanel.getStyleClass().add("metadata-panel");
        infoHint.setWrapText(true);
        infoHint.setMaxWidth(Double.MAX_VALUE);
        VBox leftPane = new VBox(0,
                new Label("Package / File Tree"), tree,
                new Separator(), metadataPanel);
        VBox.setVgrow(tree, javafx.scene.layout.Priority.ALWAYS);
        SplitPane split = new SplitPane(leftPane, preview);
        split.setDividerPositions(0.31);

        progress.setVisible(false);
        progress.setMaxSize(18, 18);
        Button themeToggle = new Button("☾");
        themeToggle.setFocusTraversable(false);
        themeToggle.setTooltip(new javafx.scene.control.Tooltip("Toggle Light / Dark Mode"));
        themeToggle.setPrefSize(34, 26);
        themeToggle.setMinSize(34, 26);
        themeToggle.setOnAction(e -> {
            darkMode = !darkMode;
            themeToggle.setText(darkMode ? "☀" : "☾");
            applyTheme((BorderPane) stage.getScene().getRoot());
        });
        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, javafx.scene.layout.Priority.ALWAYS);
        HBox footer = new HBox(10, progress, status, footerSpacer, themeToggle);
        footer.setPadding(new Insets(4, 2, 2, 2));
        footer.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        BorderPane layoutRoot = new BorderPane(split, toolbar, null, footer, null);
        layoutRoot.setPadding(new Insets(8));
        Scene scene = new Scene(layoutRoot, 1120, 720);
        if (sceneStylesheet != null) scene.getStylesheets().add(sceneStylesheet);
        stage.setScene(scene);
        applyTheme(layoutRoot);
        stage.show();
    }

    private boolean isExternalOpenFile(TreeItem<String> item) {
        ArchiveTextRef ref = archiveFiles.get(item);
        if (ref == null) return false;
        String name = ref.entryName().toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".mf") || name.endsWith(".tar");
    }

    /** 선택한 아카이브 내부 파일을 임시 파일로 추출해 OS 기본 연결 프로그램으로 엽니다. */
    private void openExternalFile(TreeItem<String> item) {
        try {
            Path file = materializeForDrag(item);
            if (file == null) {
                status.setText("This is not a file item that can be opened.");
                return;
            }
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                status.setText("Opening external files is not supported in this environment.");
                return;
            }
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            String extension = item.getValue().toLowerCase(java.util.Locale.ROOT);
            if (os.contains("win") && (extension.endsWith(".mf") || extension.endsWith(".tar"))) {
                new ProcessBuilder("explorer.exe", "/select," + file.toAbsolutePath()).start();
            } else {
                Desktop.getDesktop().open(file.toFile());
            }
            status.setText("Opened with external application: " + item.getValue());
        } catch (Exception ex) {
            status.setText("Failed to open file: " + ex.getMessage());
            showError("File Open Failed", ex);
        }
    }

    private void applyTheme(BorderPane root) {
        root.getStyleClass().removeAll("theme-light", "theme-dark");
        root.getStyleClass().add(darkMode ? "theme-dark" : "theme-light");
        preview.setDarkTheme(darkMode);
        tree.refresh();
    }

    private void chooseFile(String description, String pattern, boolean isClass) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(description + " Selected");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(description, pattern));

        File file = chooser.showOpenDialog(stage);
        if (file == null) return;

        selectedFile = file;
        if (metadataTask != null) metadataTask.cancel();
        metadataTask = null;
        selectionGeneration++;
        updateBasicMetadata(file, isClass);
        if (!isClass) scanJarMetadata(file);
        if (previewTask != null) previewTask.cancel();
        previewTask = null;
        previewTaskRunning = false;
        classPaths.clear();
        textPaths.clear();
        archiveFiles.clear();
        searchHighlights.clear();
        classSearch.clear();
        resetPreviewCache();

        if (isClass) {
            TreeItem<String> root = new TreeItem<>(file.getName());
            root.setExpanded(true);
            tree.setRoot(root);
            classPaths.put(root, file.getName().replaceFirst("(?i)\\.class$", ".java"));
            preview.replaceText("CLASS file selected.\n"
                    + "Select a file in the left pane to display its Java source.");
            tree.getSelectionModel().select(root);
        } else {
            // 이전 파일에서 선택된 항목이 새 트리에 남지 않도록 선택을 초기화합니다.
            tree.getSelectionModel().clearSelection();
            loadJarTree(file);
            tree.getSelectionModel().clearSelection();
            preview.replaceText("JAR File: " + file.getAbsolutePath()
                    + "\\n왼쪽 트리에서 CLASS, MD, JSON, TXT, LOG, HTML, GRADLE, XML, BAT, KTS, BIN 등의 파일을 선택하세요.\\n"
                    + "Select an image file (PNG, JPG, BMP, WEBP, ICO) to open it in the default image viewer.");
        }
        status.setText("Selected: " + file.getName());
    }

    /**
     * 바깥 JAR와 내부 JAR의 디렉터리/파일을 재귀적으로 트리에 표시합니다.
     * 내부 xxx.jar는 트리에서 xxx 폴더로 표시됩니다.
     */

    private void updateBasicMetadata(File file, boolean isClass) {
        infoJarName.setText("File Name: " + file.getName());
        infoSignature.setText(isClass ? "Digital Signature: Not applicable to CLASS files" : "Digital Signature: Checking...");
        infoClassCount.setText(isClass ? "CLASS Count: 1" : "CLASS Count: Calculating...");
        infoJarSize.setText("File Size: " + formatBytes(file.length()));
        infoZipEstimate.setText(isClass ? "Estimated ZIP Size: May change after decompilation" : "Estimated ZIP Size: Calculating...");
        infoHint.setText("Indicates whether signature files are present. This does not verify the trustworthiness of the digital signature certificate.");
    }

    private void scanJarMetadata(File file) {
        final long generation = selectionGeneration;
        Task<Void> task = new Task<>() {
            private String signature;
            private long classes;
            private long classBytes;
            private long resourceCompressedBytes;

            @Override
            protected Void call() throws Exception {
                boolean hasSignatureFiles = false;
                try (ZipFile zip = new ZipFile(file)) {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    int count = 0;
                    while (entries.hasMoreElements()) {
                        if (isCancelled()) return null;
                        ZipEntry entry = entries.nextElement();
                        if (++count > 200_000) throw new IOException("The JAR contains more than 200,000 entries.");
                        if (entry.isDirectory()) continue;
                        String upper = entry.getName().replace('\\', '/').toUpperCase(Locale.ROOT);
                        if (upper.startsWith("META-INF/") &&
                                (upper.endsWith(".SF") || upper.endsWith(".RSA")
                                || upper.endsWith(".DSA") || upper.endsWith(".EC")
                                || upper.matches("META-INF/SIG-[^/]+"))) {
                            hasSignatureFiles = true;
                        }
                        if (upper.endsWith(".CLASS")) {
                            classes++;
                            if (entry.getSize() > 0) classBytes = safeAdd(classBytes, entry.getSize());
                        } else if (entry.getCompressedSize() > 0) {
                            resourceCompressedBytes = safeAdd(resourceCompressedBytes, entry.getCompressedSize());
                        }
                    }
                }
                signature = hasSignatureFiles ? "Signature file found (validity not verified)" : "No signature file";
                return null;
            }

            @Override
            protected void succeeded() {
                if (generation != selectionGeneration || isCancelled()) return;
                infoSignature.setText("Digital Signature: " + signature);
                infoClassCount.setText("CLASS Count: " + String.format(Locale.ROOT, "%,d", classes));
                long estimate = safeAdd(resourceCompressedBytes, (long) (classBytes * 0.70d));
                infoZipEstimate.setText("Estimated ZIP Size: Approx. " + formatBytes(estimate));
                infoHint.setText("This estimate is based on class-file byte sizes. The actual decompiled ZIP size may differ.");
                metadataTask = null;
            }

            @Override
            protected void failed() {
                if (generation != selectionGeneration) return;
                infoSignature.setText("Digital Signature: Check failed");
                infoClassCount.setText("CLASS Count: Check failed");
                infoZipEstimate.setText("Estimated ZIP Size: Unavailable");
                infoHint.setText("Failed to read JAR: " + (getException() == null ? "Unknown error" : getException().getMessage()));
                metadataTask = null;
            }
        };
        metadataTask = task;
        Thread worker = new Thread(task, "vineflower-metadata-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private static long safeAdd(long a, long b) {
        if (b > 0 && a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }

    private static String formatBytes(long bytes) {
        if (bytes < 0) return "Unknown";
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.ROOT, "%.2f %s", value, units[unit]);
    }

    private void loadJarTree(File jar) {
        TreeItem<String> root = new TreeItem<>(jar.getName());
        root.setExpanded(true);
        classPaths.clear();
        textPaths.clear();
        archiveFiles.clear();
        tree.setRoot(root);
        try {
            addArchiveTree(jar, root, "", 0, List.of());
        } catch (Exception ex) {
            showError("JAR Read Failed", ex);
        }
    }

    private void addArchiveTree(File archive, TreeItem<String> parent,
                                String outputPrefix, int depth,
                                List<String> nestedJarChain) throws IOException {
        if (depth > MAX_NESTED_JAR_DEPTH) {
            parent.getChildren().add(new TreeItem<>("[Nested JAR depth limit exceeded]"));
            return;
        }

        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int entryCount = 0;
            while (entries.hasMoreElements()) {
                if (++entryCount > 200_000) {
                    throw new IOException("The archive contains more than 200,000 entries.");
                }
                ZipEntry entry = entries.nextElement();
                String entryName = normalizeEntry(entry.getName());
                if (entryName.isEmpty()) continue;

                if (isJar(entryName) && !entry.isDirectory()) {
                    String nestedFolder = removeExtension(entryName);
                    TreeItem<String> nestedNode =
                            addPath(parent, nestedFolder, null);
                    nestedNode.setExpanded(true);

                    Path temp = Files.createTempFile("vineflower-tree-", ".jar");
                    try {
                        try (var in = zip.getInputStream(entry)) {
                            copyLimited(in, temp, 256L * 1024 * 1024);
                        }
                        List<String> nextChain = new ArrayList<>(nestedJarChain);
                        nextChain.add(entryName);
                        addArchiveTree(temp.toFile(), nestedNode,
                                outputPrefix + nestedFolder + "/", depth + 1,
                                List.copyOf(nextChain));
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                    continue;
                }

                String displayPath = entry.isDirectory()
                        ? entryName : entryName;
                String outputPath = outputPrefix + displayPath;

                if (entry.isDirectory()) {
                    addPath(parent, displayPath, null).setExpanded(true);
                } else if (entryName.toLowerCase(java.util.Locale.ROOT).endsWith(".class")
                        && !entryName.equals("module-info.class")
                        && !entryName.endsWith("/module-info.class")) {
                    String javaPath = outputPath.substring(
                            0, outputPath.length() - ".class".length()) + ".java";
                    TreeItem<String> classNode = addPath(parent, displayPath, javaPath);
                    archiveFiles.put(classNode, new ArchiveTextRef(
                            List.copyOf(nestedJarChain), entryName));
                } else {
                    TreeItem<String> node = addPath(parent, displayPath, null);
                    ArchiveTextRef ref = new ArchiveTextRef(
                            List.copyOf(nestedJarChain), entryName);
                    archiveFiles.put(node, ref);
                    if (isPreviewableText(entryName)) {
                        textPaths.put(node, ref);
                    }
                }
            }
        }
    }

    private static boolean isPreviewableImage(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".bmp")
                || lower.endsWith(".webp") || lower.endsWith(".ico")
                || lower.endsWith(".gif");
    }

    /** JAR 내부 이미지를 임시 파일로 추출하여 운영체제의 기본 이미지 뷰어로 엽니다. */
    private void showArchiveImage(TreeItem<String> item) {
        try {
            Path imagePath = materializeForDrag(item);
            if (imagePath == null) {
                status.setText("Unable to extract image file.");
                return;
            }
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                status.setText("The default image viewer cannot be launched in this environment.");
                return;
            }
            Desktop.getDesktop().open(imagePath.toFile());
            status.setText("Opened in image viewer: " + item.getValue());
        } catch (Exception ex) {
            status.setText("Failed to open image: " + ex.getMessage());
            showError("Image Open Failed", ex);
        }
    }

    private static boolean isPreviewableText(String name) {
        String lower = name.toLowerCase();
        return lower.endsWith(".md") || lower.endsWith(".markdown")
                || lower.endsWith(".json") || lower.endsWith(".txt")
                || lower.endsWith(".gradle") || lower.endsWith(".xml")
                || lower.endsWith(".bat") || lower.endsWith(".kts")
                || lower.endsWith(".bin") || lower.endsWith(".properties")
                || lower.endsWith(".log") || lower.endsWith(".html");
    }

    /**
     * 선택한 트리 파일을 실제 임시 파일로 준비합니다.
     * JavaFX 외부 드래그 앤 드롭은 파일 시스템 경로를 전달하므로,
     * JAR 안의 파일은 임시 디렉터리에 원본 바이트 그대로 추출합니다.
     */
    private Path materializeForDrag(TreeItem<String> item) throws IOException {
        if (selectedFile == null) return null;

        // 단독 CLASS 파일을 열었을 때는 원본 파일을 그대로 전달합니다.
        if (selectedFile.isFile()
                && selectedFile.getName().equals(item.getValue())
                && selectedFile.getName().toLowerCase(Locale.ROOT).endsWith(".class")
                && archiveFiles.get(item) == null) {
            return selectedFile.toPath();
        }

        ArchiveTextRef ref = archiveFiles.get(item);
        if (ref == null) return null; // 폴더 등 실제 파일이 아닌 항목
        byte[] archiveBytes = Files.readAllBytes(selectedFile.toPath());
        for (String nestedJar : ref.nestedJars()) {
            archiveBytes = extractZipEntry(archiveBytes, nestedJar);
        }
        byte[] bytes = extractZipEntry(archiveBytes, ref.entryName());

        Path dragRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "vineflower-drag-export");
        Files.createDirectories(dragRoot);
        Path dragDirectory = Files.createTempDirectory(dragRoot, "drag-");
        String safeName = Path.of(ref.entryName()).getFileName().toString();
        Path target = dragDirectory.resolve(safeName);
        Files.write(target, bytes);
        target.toFile().deleteOnExit();
        dragDirectory.toFile().deleteOnExit();
        return target;
    }

    /** 트리에서 선택한 JAR 내부 텍스트 파일을 읽어 표시합니다. 중첩 JAR도 지원합니다. */
    private void showArchiveText(ArchiveTextRef ref) {
        if (selectedFile == null) return;
        try {
            byte[] archiveBytes = Files.readAllBytes(selectedFile.toPath());
            for (String nestedJar : ref.nestedJars()) {
                archiveBytes = extractZipEntry(archiveBytes, nestedJar);
            }
            byte[] content = extractZipEntry(archiveBytes, ref.entryName());
            final int maxPreviewBytes = 4 * 1024 * 1024;
            if (content.length > maxPreviewBytes) {
                preview.replaceText("Preview skipped because the file is too large ("
                        + String.format(java.util.Locale.ROOT, "%,d", content.length)
                        + " bytes). You can extract the original file by dragging it from the tree.");
                status.setText("Preview skipped: file size limit exceeded");
                return;
            }
            preview.replaceText(new String(content, java.nio.charset.StandardCharsets.UTF_8));
            status.setText("Displaying text file: " + ref.entryName());
        } catch (Exception ex) {
            preview.replaceText("Unable to read text file.\n" + ex.getMessage());
            status.setText("Text File Read Failed");
        }
    }

    private static byte[] extractZipEntry(byte[] zipBytes, String wantedEntry)
            throws IOException {
        try (ZipInputStream in = new ZipInputStream(
                new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (!entry.isDirectory()
                        && normalizeEntry(entry.getName()).equals(normalizeEntry(wantedEntry))) {
                    // 압축 해제 폭탄이나 비정상적으로 큰 엔트리로 인한 메모리 고갈을 방지합니다.
                    final int maxEntryBytes = 256 * 1024 * 1024;
                    byte[] bytes = in.readNBytes(maxEntryBytes + 1);
                    if (bytes.length > maxEntryBytes) {
                        throw new IOException("Archive entry is too large (maximum 256 MiB): "
                                + wantedEntry);
                    }
                    return bytes;
                }
            }
        }
        throw new IOException("File not found in archive: " + wantedEntry);
    }

    private static void copyLimited(java.io.InputStream input, Path target, long limit)
            throws IOException {
        try (var in = input;
             var out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    throw new IOException("Nested JAR size exceeds the 256 MiB limit.");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    private TreeItem<String> addPath(TreeItem<String> root, String path,
                                     String javaPath) {
        String[] parts = path.split("/");
        TreeItem<String> current = root;
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            TreeItem<String> next = null;
            for (TreeItem<String> child : current.getChildren()) {
                if (child.getValue().equals(parts[i])) {
                    next = child;
                    break;
                }
            }
            if (next == null) {
                next = new TreeItem<>(parts[i]);
                current.getChildren().add(next);
            }
            current = next;
        }
        if (javaPath != null) classPaths.put(current, javaPath);
        return current;
    }

    /**
     * CLASS 파일명 검색. 가장 가까운 이름이 하나면 해당 트리 항목으로 이동하고,
     * 동점이면 모든 후보를 파란색으로 강조합니다.
     */
    private void searchClass() {
        String query = classSearch.getText() == null
                ? "" : classSearch.getText().trim();
        searchHighlights.clear();
        tree.refresh();

        if (query.isEmpty()) {
            status.setText("Enter a search term.");
            return;
        }

        if (classPaths.isEmpty()) {
            status.setText("Open a JAR or CLASS file first.");
            return;
        }

        String normalizedQuery = query.toLowerCase(java.util.Locale.ROOT);
        List<SearchMatch> matches = new ArrayList<>(classPaths.size());
        for (Map.Entry<TreeItem<String>, String> entry : classPaths.entrySet()) {
            String javaPath = entry.getValue();
            String fileName = javaPath.substring(javaPath.lastIndexOf('/') + 1);
            String className = fileName.toLowerCase().endsWith(".java")
                    ? fileName.substring(0, fileName.length() - 5)
                    : fileName.toLowerCase().endsWith(".class")
                            ? fileName.substring(0, fileName.length() - 6) : fileName;
            double score = similarityDistance(normalizedQuery, className.toLowerCase(java.util.Locale.ROOT));
            matches.add(new SearchMatch(entry.getKey(), javaPath, score));
        }

        matches.sort(Comparator.comparingDouble(SearchMatch::score));
        if (matches.isEmpty()) {
            status.setText("No search results for: " + query);
            return;
        }

        double bestScore = matches.get(0).score();
        // 완전히 다른 이름으로 잘못 이동하지 않도록 유사도가 낮으면 결과가 없다고 처리
        if (bestScore > 0.55) {
            status.setText("No matching CLASS found: " + query);
            return;
        }

        List<SearchMatch> bestMatches = matches.stream()
                .filter(match -> Math.abs(match.score() - bestScore) < 0.000001)
                .toList();

        if (bestMatches.size() == 1) {
            TreeItem<String> target = bestMatches.get(0).item();
            expandParents(target);
            tree.getSelectionModel().select(target);
            tree.scrollTo(tree.getRow(target));
            status.setText("Search results: " + bestMatches.get(0).javaPath());
        } else {
            for (SearchMatch match : bestMatches) {
                searchHighlights.add(match.item());
                expandParents(match.item());
            }
            tree.refresh();
            TreeItem<String> first = bestMatches.get(0).item();
            tree.getSelectionModel().clearSelection();
            tree.scrollTo(tree.getRow(first));
            status.setText("Similar CLASS files found: " + bestMatches.size()
                    + " matches. Select one of the items highlighted in blue.");
        }
    }

    private record SearchMatch(TreeItem<String> item, String javaPath, double score) {}

    private static void expandParents(TreeItem<String> item) {
        TreeItem<String> parent = item.getParent();
        while (parent != null) {
            parent.setExpanded(true);
            parent = parent.getParent();
        }
    }

    /** Levenshtein 편집 거리를 긴 문자열 길이로 나눈 값(낮을수록 유사). */
    private static double similarityDistance(String a, String b) {
        if (a.equals(b)) return 0.0;
        if (a.isEmpty() || b.isEmpty()) return 1.0;
        // 검색어가 클래스명 안에 그대로 포함되면 오타 유사도보다 우선합니다.
        if (b.contains(a)) return 0.5 * (b.length() - a.length()) / b.length();

        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;

        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(
                        Math.min(current[j - 1] + 1, previous[j] + 1),
                        previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return (double) previous[b.length()] / Math.max(a.length(), b.length());
    }

    private void showClassSource(String javaRelativePath) {
        if (selectedFile == null || previewTaskRunning) return;
        if (previewCacheReady) {
            displayCachedSource(javaRelativePath);
            return;
        }

        previewTaskRunning = true;
        preview.replaceText("Generating Java source...");
        status.setText("Decompiling for preview...");

        File input = selectedFile;
        long taskGeneration = selectionGeneration;
        Task<Path> task = new Task<>() {
            @Override
            protected Path call() throws Exception {
                Path cache = Files.createTempDirectory("vineflower-preview-");
                if (input.getName().toLowerCase(Locale.ROOT).endsWith(".class")) {
                    new Decompiler.Builder()
                            .inputs(input)
                            .output(new DirectoryResultSaver(cache.toFile()))
                            .build().decompile();
                } else {
                    Path nestedTemp = Files.createTempDirectory("vineflower-nested-");
                    try {
                        ArchiveDecompiler.decompileRecursively(input, cache, nestedTemp);
                    } finally {
                        deleteRecursively(nestedTemp);
                    }
                }
                return cache;
            }
        };

        previewTask = task;
        progress.visibleProperty().bind(task.runningProperty());
        task.setOnSucceeded(event -> {
            if (taskGeneration != selectionGeneration) {
                deleteRecursively(task.getValue());
                return;
            }
            progress.visibleProperty().unbind();
            progress.setVisible(false);
            previewTaskRunning = false;
            previewTask = null;
            previewCacheDir = task.getValue();
            previewCacheReady = true;
            status.setText("Preview is ready");
            displayCachedSource(javaRelativePath);
        });
        task.setOnFailed(event -> {
            if (taskGeneration != selectionGeneration) return;
            progress.visibleProperty().unbind();
            progress.setVisible(false);
            previewTaskRunning = false;
            previewTask = null;
            Throwable error = task.getException();
            preview.replaceText("Decompilation failed: "
                    + (error == null ? "Unknown error" : error.getMessage()));
            status.setText("Preview decompilation failed");
        });

        Thread worker = new Thread(task, "vineflower-preview-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void displayCachedSource(String javaRelativePath) {
        if (previewCacheDir == null) return;
        try {
            String normalized = normalizeEntry(javaRelativePath);
            int dollar = normalized.lastIndexOf('$');
            if (dollar >= 0) {
                normalized = normalized.substring(0, dollar) + ".java";
            }
            Path source = previewCacheDir.resolve(normalized).normalize();

            if (!source.startsWith(previewCacheDir) || !Files.isRegularFile(source)) {
                // 단일 CLASS 파일 또는 패키지 경로 차이를 위한 파일명 검색
                String expectedName = Path.of(normalized).getFileName().toString();
                try (var paths = Files.walk(previewCacheDir)) {
                    source = paths.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().equals(expectedName))
                            .findFirst().orElse(null);
                }
            }

            if (source == null || !Files.isRegularFile(source)) {
                preview.replaceText("Decompilation completed, but no Java file was found.\n"
                        + "Expected path: " + javaRelativePath);
                return;
            }
            preview.replaceText(Files.readString(source));
            status.setText("Displaying: " + source.getFileName());
        } catch (Exception ex) {
            preview.replaceText("Failed to display source: " + ex.getMessage());
            status.setText("Source Display Failed");
        }
    }

    private void resetPreviewCache() {
        previewCacheReady = false;
        if (previewCacheDir == null) return;
        Path oldCache = previewCacheDir;
        previewCacheDir = null;
        Thread cleanup = new Thread(() -> deleteRecursively(oldCache),
                "vineflower-cache-cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    private void decompileAll() {
        if (selectedFile == null) {
            status.setText("Select a JAR or CLASS file first.");
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save Decompiled ZIP As");
        chooser.setInitialFileName(
                stripExtension(selectedFile.getName()) + "_Decompiled.zip");
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("ZIP File", "*.zip"));

        File output = chooser.showSaveDialog(stage);
        if (output == null) return;
        if (!output.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
            output = new File(output.getParentFile(), output.getName() + ".zip");
        }
        if (output.exists()) {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "A file with this name already exists. Overwrite it?",
                    ButtonType.YES, ButtonType.NO);
            confirm.setHeaderText(output.getName());
            if (confirm.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) return;
        }

        final File inputFile = selectedFile;
        final File outputFile = output;
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() throws Exception {
                updateMessage("Decompiling all files...");
                Path tempRoot = Files.createTempDirectory("vineflower-export-");
                try {
                    Path result = tempRoot.resolve("result");
                    Files.createDirectories(result);
                    if (inputFile.getName().toLowerCase(Locale.ROOT).endsWith(".class")) {
                        new Decompiler.Builder()
                                .inputs(inputFile)
                                .output(new DirectoryResultSaver(result.toFile()))
                                .build().decompile();
                    } else {
                        ArchiveDecompiler.decompileRecursively(
                                inputFile, result, tempRoot.resolve("nested"));
                    }
                    updateMessage("Creating ZIP file...");
                    Path outputPath = outputFile.toPath().toAbsolutePath().normalize();
                    Path outputParent = outputPath.getParent();
                    if (outputParent == null) throw new IOException("The save path is invalid.");
                    Files.createDirectories(outputParent);
                    Path stagedZip = Files.createTempFile(outputParent, ".vineflower-", ".tmp");
                    try {
                        zipDirectory(result, stagedZip);
                        try {
                            Files.move(stagedZip, outputPath,
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                            Files.move(stagedZip, outputPath,
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                    } finally {
                        Files.deleteIfExists(stagedZip);
                    }
                } finally {
                    deleteRecursively(tempRoot);
                }
                return null;
            }
        };

        progress.visibleProperty().bind(task.runningProperty());
        status.textProperty().bind(task.messageProperty());
        task.setOnSucceeded(event -> {
            progress.visibleProperty().unbind();
            progress.setVisible(false);
            status.textProperty().unbind();
            status.setText("Completed: " + outputFile.getAbsolutePath());
            new Alert(Alert.AlertType.INFORMATION,
                    "Decompiled ZIP created successfully.\n"
                            + outputFile.getAbsolutePath(),
                    ButtonType.OK).showAndWait();
        });
        task.setOnFailed(event -> {
            progress.visibleProperty().unbind();
            progress.setVisible(false);
            status.textProperty().unbind();
            status.setText("Decompilation Failed");
            showError("Decompilation Failed", task.getException());
        });

        Thread worker = new Thread(task, "vineflower-zip-worker");
        worker.setDaemon(true);
        worker.start();
    }

    private static void zipDirectory(Path directory, Path zipFile) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(
                     new java.io.BufferedOutputStream(Files.newOutputStream(zipFile)));
             var paths = Files.walk(directory)) {
            // 리스트를 만들지 않고 순회해 대형 결과의 경로 목록 메모리를 절약합니다.
            var iterator = paths.filter(Files::isRegularFile).iterator();
            while (iterator.hasNext()) {
                Path path = iterator.next();
                String name = directory.relativize(path).toString()
                        .replace(File.separatorChar, '/');
                out.putNextEntry(new ZipEntry(name));
                Files.copy(path, out);
                out.closeEntry();
            }
        }
    }

    private static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) return;
        try (var paths = Files.walk(path)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); }
                catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
    }

    private static String normalizeEntry(String name) {
        String value = name.replace('\\', '/');
        while (value.startsWith("/")) value = value.substring(1);
        Path normalized = Path.of(value).normalize();
        if (normalized.startsWith("..")) return "";
        String result = normalized.toString().replace(File.separatorChar, '/');
        return result.equals(".") ? "" : result;
    }

    private static boolean isJar(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private static String removeExtension(String name) {
        return name.substring(0, name.length() - 4);
    }

    private String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private void showError(String title, Throwable ex) {
        String message = ex == null ? "Unknown error"
                : ex.getClass().getSimpleName() + ": " + ex.getMessage();
        new Alert(Alert.AlertType.ERROR, message, ButtonType.OK).showAndWait();
    }

    @Override
    public void stop() {
        if (metadataTask != null) metadataTask.cancel();
        if (previewTask != null) previewTask.cancel();
        resetPreviewCache();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
