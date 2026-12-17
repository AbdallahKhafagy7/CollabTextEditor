
package ui;

import crdt.*;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.*;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class EditorUI extends Application {

    // ── CRDT Controller ──────────────────────────────────────────────
    private CollaborativeDocumentController controller;
    private BlockId currentBlockId;

    // ── Session info ─────────────────────────────────────────────────
    private String username;
    private String sessionId;
    private String editorSessionId;
    private String viewerSessionId;
    private boolean readOnlyMode;
    private int userId;
    private String userColor;

    // ── UI state ─────────────────────────────────────────────────────
    private boolean isBold   = false;
    private boolean isItalic = false;
    private int caretPos = 0;

    // ── Selection state ───────────────────────────────────────────────
    private int     selectionAnchorPos     = -1;
    private BlockId selectionAnchorBlockId = null;
    private int     selectionStart         = -1;   // -1 means no selection
    private int     selectionEnd           = -1;
    private BlockId selectionBlockId       = null; // block the selection lives in

    // Active users keyed by userId -> {username, color}; remote cursors keyed by userId
    private final Map<Integer, String[]> activeUsers = new LinkedHashMap<>();
    private final Map<Integer, RemoteCursor> remoteCursors = new HashMap<>();

    // ── Authorship colors (bonus 2.2) ───────────────────────────────
    private static final String[] AUTHOR_PALETTE = {
            "#c0392b", "#2980b9", "#27ae60", "#8e44ad", "#d35400", "#16a085", "#7f8c8d", "#b7950b"
    };
    private boolean authorsMode = false;
    private List<Integer> sortedAuthors = new ArrayList<>();          // distinct authors of the whole document, ascending
    private final Map<Integer, String> knownNames = new HashMap<>();   // userId -> username (from presence)

    private static class RemoteCursor {
        private final String username;
        private final String color;
        private final BlockId blockId;
        private final int caretPos;

        private final int start, end;

        private RemoteCursor(String username, String color, BlockId blockId, int caretPos, int start, int end) {
            this.start = start;
            this.end = end;
            this.username = username;
            this.color = color;
            this.blockId = blockId;
            this.caretPos = Math.max(caretPos, 0);
        }

    }

    private static class MousePosition {
        private final BlockId blockId;
        private final int caretPos;

        private MousePosition(BlockId blockId, int caretPos) {
            this.blockId = blockId;
            this.caretPos = caretPos;
        }
    }

    private static class ClipboardCharacter {
        private final char value;
        private final boolean bold;
        private final boolean italic;
        private final int author;

        private ClipboardCharacter(char value, boolean bold, boolean italic, int author) {
            this.value = value;
            this.bold = bold;
            this.italic = italic;
            this.author = author;
        }
    }

    // ── UI nodes ─────────────────────────────────────────────────────
    private Stage primaryStage;
    private TextFlow textFlow;
    private VBox usersListBox;
    private Label statusLabel;
    private Button boldBtn;
    private Button italicBtn;

    // ── Flags ─────────────────────────────────────────────────────────
    private boolean suppressListener = false;
    private boolean applyingRemote   = false;
    private boolean pendingJoinFlow  = false;
    private boolean suppressCursorAnnouncement = false;
    private String lastJoinAttemptedId = "";
    private List<ClipboardCharacter> internalClipboard = List.of();

    // Server Connection
    private Network.ClientConnection clientConnection;
    private String serverAddress = "localhost:8080";      // host:port, endpoint is /ws
    private String docName = "Untitled Document";
    private String pendingOpenUser = "";
    private String pendingOpenUrl = "";

    // ─────────────────────────────────────────────────────────────────
    //  ENTRY POINT
    // ─────────────────────────────────────────────────────────────────

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        stage.setTitle("Collaborative Text Editor");
        showEntryChoiceScreen();
    }

    @Override
    public void stop() {
        if (clientConnection != null) clientConnection.disconnect();
    }

    // ─────────────────────────────────────────────────────────────────
    //  SCREEN 1 — ENTRY CHOICE
    // ─────────────────────────────────────────────────────────────────

    private void showEntryChoiceScreen() {
        Label title = new Label("Collaborative Text Editor");
        title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: #2c3e50;");

        Button createBtn = new Button("Create New Session");
        createBtn.setStyle("-fx-pref-width: 260px; -fx-pref-height: 40px;");
        createBtn.setOnAction(e -> showCreateSessionScreen());

        Button joinBtn = new Button("Join Existing Session");
        joinBtn.setStyle("-fx-pref-width: 260px; -fx-pref-height: 40px;");
        joinBtn.setOnAction(e -> showJoinSessionScreen());

        Button openBtn = new Button("Open File");
        openBtn.setStyle("-fx-pref-width: 260px; -fx-pref-height: 40px;");
        openBtn.setOnAction(e -> showOpenFileScreen());

        VBox root = new VBox(16, title, createBtn, joinBtn, openBtn);
        root.setAlignment(Pos.CENTER);
        root.setPadding(new Insets(40));
        root.setStyle("-fx-background-color: #ecf0f1;");
        primaryStage.setScene(new Scene(root, 520, 360));
        primaryStage.show();
    }

    private void showCreateSessionScreen() {
        TextField userField = new TextField();
        userField.setPromptText("Enter your name...");
        TextField serverField = serverField();
        Label errorLabel = new Label();
        Button createBtn = new Button("Create");
        createBtn.setOnAction(e -> {
            String uname = userField.getText().trim();
            if (uname.isEmpty()) { errorLabel.setText("Please enter your name."); return; }
            initializeSession(uname, "CREATE", "", serverUrl(serverField));
        });
        VBox root = new VBox(10, new Label("Create Session"), new Label("Username"), userField, new Label("Server (host:port)"), serverField, errorLabel, createBtn);
        root.setPadding(new Insets(30));
        root.setAlignment(Pos.CENTER_LEFT);
        primaryStage.setScene(new Scene(new VBox(root), 520, 320));
    }

    private void showJoinSessionScreen() {
        showJoinSessionScreen("", "", "");
    }

    private void showJoinSessionScreen(String presetUser, String presetSessionId, String errorMessage) {
        TextField userField = new TextField(presetUser);
        TextField sessionField = new TextField(presetSessionId);
        sessionField.setPromptText("Editor or viewer session ID...");
        TextField serverField = serverField();
        Label errorLabel = new Label(errorMessage);
        errorLabel.setStyle("-fx-text-fill: #e74c3c;");
        Button joinBtn = new Button("Join");
        joinBtn.setOnAction(e -> {
            String uname = userField.getText().trim();
            String sid = sessionField.getText().trim();
            if (uname.isEmpty() || sid.isEmpty()) { errorLabel.setText("Please fill in both fields."); return; }
            lastJoinAttemptedId = sid;
            initializeSession(uname, "JOIN", sid, serverUrl(serverField));
        });
        VBox root = new VBox(10, new Label("Join Session"), new Label("Username"), userField, new Label("Session ID"), sessionField, new Label("Server (host:port)"), serverField, errorLabel, joinBtn);
        root.setPadding(new Insets(30));
        root.setAlignment(Pos.CENTER_LEFT);
        primaryStage.setScene(new Scene(new VBox(root), 520, 420));
    }

    private void showOpenFileScreen() {
        TextField userField = new TextField();
        userField.setPromptText("Enter your name...");
        TextField serverField = serverField();
        Label errorLabel = new Label();
        errorLabel.setStyle("-fx-text-fill: #e74c3c;");
        Button listBtn = new Button("Show files");
        listBtn.setOnAction(e -> {
            String uname = userField.getText().trim();
            if (uname.isEmpty()) { errorLabel.setText("Please enter your name."); return; }
            pendingOpenUser = uname;
            pendingOpenUrl = serverUrl(serverField);
            new Network.ClientConnection(this, pendingOpenUrl, "LIST", "").connect();   // answer arrives in onDocumentList
        });
        VBox root = new VBox(10, new Label("Open File"), new Label("Username"), userField, new Label("Server (host:port)"), serverField, errorLabel, listBtn);
        root.setPadding(new Insets(30));
        root.setAlignment(Pos.CENTER_LEFT);
        primaryStage.setScene(new Scene(new VBox(root), 520, 380));
    }

    private TextField serverField() {
        TextField f = new TextField(serverAddress);
        f.setPromptText("localhost:8080");
        return f;
    }

    private String serverUrl(TextField f) {
        String a = f.getText().trim();
        serverAddress = a.isEmpty() ? "localhost:8080" : a;
        return "ws://" + serverAddress + "/ws";
    }

    /** mode: CREATE | JOIN (target = sharing code) | OPEN (target = editor code). The editor screen opens on ACCEPT. */
    private void initializeSession(String uname, String mode, String target, String url) {
        username = uname;
        sessionId = "";
        editorSessionId = "";
        viewerSessionId = "";
        readOnlyMode = false;
        lastJoinAttemptedId = target;
        userId = 1 + new java.util.Random().nextInt(1_000_000_000);
        controller = new CollaborativeDocumentController(userId);
        currentBlockId = controller.createFirstBlock();      // replaced by the server snapshot
        userColor = randomColor(userId);
        activeUsers.clear();
        activeUsers.put(userId, new String[]{username, userColor});
        knownNames.put(userId, username);

        pendingJoinFlow = true;
        clientConnection = new Network.ClientConnection(this, url, mode, target);
        clientConnection.connect();
    }

    // ─────────────────────────────────────────────────────────────────
    //  SCREEN 2 — EDITOR
    // ─────────────────────────────────────────────────────────────────

    private void showEditorScreen() {
        primaryStage.setTitle("Editor — " + docName + " | " + username);

        // ── Top bar ──────────────────────────────────────────────────
        String headerText = readOnlyMode
                ? "Collaborative Editor (Viewer Mode)"
                : "Editor code: " + editorSessionId + " | Viewer code: " + viewerSessionId;

        Label sessionInfo = new Label(headerText);
        sessionInfo.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: white;");

        Button copyEditorBtn = new Button("Copy Editor ID");
        copyEditorBtn.setStyle(toolbarBtnStyle(false));
        copyEditorBtn.setOnAction(e -> copyToClipboard(editorSessionId));
        copyEditorBtn.setVisible(!readOnlyMode); // Only editors see this

        Button copyViewerBtn = new Button("Copy Viewer ID");
        copyViewerBtn.setStyle(toolbarBtnStyle(false));
        copyViewerBtn.setOnAction(e -> copyToClipboard(viewerSessionId));
        copyViewerBtn.setVisible(!readOnlyMode); // Only editors see this

        statusLabel = new Label("● Connected");
        statusLabel.setStyle("-fx-text-fill: #2ecc71; -fx-font-size: 12px;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox topBar = new HBox(12, sessionInfo, copyEditorBtn, copyViewerBtn, spacer, statusLabel);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(8, 16, 8, 16));
        topBar.setStyle("-fx-background-color: #2c3e50;");

        // ── Toolbar ──────────────────────────────────────────────────
        boldBtn = new Button("B");
        boldBtn.setStyle(toolbarBtnStyle(false) + "-fx-font-weight: bold;");
        boldBtn.setOnAction(e -> toggleBold());

        italicBtn = new Button("I");
        italicBtn.setStyle(toolbarBtnStyle(false) + "-fx-font-style: italic;");
        italicBtn.setOnAction(e -> toggleItalic());

        Label formatLabel = new Label("Format:");
        formatLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: #555;");

        Button importBtn = new Button("Import");
        importBtn.setStyle(toolbarBtnStyle(false));
        importBtn.setOnAction(e -> importFromTxtFile());

        Button exportBtn = new Button("Export");
        exportBtn.setStyle(toolbarBtnStyle(false));
        exportBtn.setOnAction(e -> exportToTxtFile());

        Button renameBtn = new Button("Rename");
        renameBtn.setStyle(toolbarBtnStyle(false));
        renameBtn.setDisable(readOnlyMode); // Viewers can't rename files
        renameBtn.setOnAction(e -> {
            TextInputDialog dialog = new TextInputDialog(docName);
            dialog.setTitle("Rename Document");
            dialog.setHeaderText("Enter a new name for this document:");
            dialog.showAndWait().ifPresent(newName -> {
                if (!newName.isBlank() && clientConnection != null) clientConnection.sendRename(newName.trim());   // title updates on RENAMED
            });
        });

        Button deleteBtn = new Button("Delete");
        deleteBtn.setStyle(toolbarBtnStyle(false) + "-fx-text-fill: #e74c3c;");
        deleteBtn.setDisable(readOnlyMode); // Viewers can't delete files
        deleteBtn.setOnAction(e -> {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "Delete this file permanently?", ButtonType.YES, ButtonType.NO);
            alert.showAndWait().ifPresent(type -> {
                if (type == ButtonType.YES) {
                    if (clientConnection != null && clientConnection.isConnected()) {
                        clientConnection.sendDeleteSession();        // server deletes and answers DELETED to everyone
                    }
                }
            });
        });

        Button moveUpBtn = new Button("▲ Block");
        moveUpBtn.setStyle(toolbarBtnStyle(false));
        moveUpBtn.setTooltip(new Tooltip("Move block up (Alt+Up)"));
        moveUpBtn.setOnAction(e -> { moveCurrentBlock(-1); textFlow.requestFocus(); });

        Button moveDownBtn = new Button("▼ Block");
        moveDownBtn.setStyle(toolbarBtnStyle(false));
        moveDownBtn.setTooltip(new Tooltip("Move block down (Alt+Down)"));
        moveDownBtn.setOnAction(e -> { moveCurrentBlock(1); textFlow.requestFocus(); });

        Button findBtn = new Button("Find/Replace");
        findBtn.setStyle(toolbarBtnStyle(false));
        findBtn.setTooltip(new Tooltip("Find and Replace All (Ctrl+H)"));
        findBtn.setOnAction(e -> showReplaceDialog());

        Button authorsBtn = new Button("Authors");
        authorsBtn.setStyle(toolbarBtnStyle(authorsMode));
        authorsBtn.setTooltip(new Tooltip("Color the text by author"));
        authorsBtn.setOnAction(e -> {
            authorsMode = !authorsMode;
            authorsBtn.setStyle(toolbarBtnStyle(authorsMode));
            refreshEditorWithoutBroadcast();
            refreshUsersList();
            textFlow.requestFocus();
        });

        // viewers: everything that edits is disabled
        for (Button b : new Button[]{boldBtn, italicBtn, importBtn, moveUpBtn, moveDownBtn, findBtn}) b.setDisable(readOnlyMode);

        HBox toolbar = new HBox(8, formatLabel, boldBtn, italicBtn, importBtn, exportBtn, moveUpBtn, moveDownBtn, findBtn, authorsBtn, renameBtn, deleteBtn);

        toolbar.setAlignment(Pos.CENTER_LEFT);
        toolbar.setPadding(new Insets(6, 16, 6, 16));
        toolbar.setStyle("-fx-background-color: #f8f9fa; -fx-border-color: #dee2e6; -fx-border-width: 0 0 1 0;");

        // ── TextFlow ─────────────────────────────────────────────────
        Pane presence = new Pane();
        presence.setManaged(false);
        presence.setMouseTransparent(true);
        textFlow = new TextFlow() {
            @Override protected void layoutChildren() {
                super.layoutChildren();
                drawPresence(presence, this);
            }
        };
        textFlow.setPadding(new Insets(24, 12, 12, 12));
        textFlow.setLineSpacing(2);
        textFlow.setFocusTraversable(true);
        textFlow.addEventFilter(KeyEvent.KEY_PRESSED, this::handleSpecialKeyPress);
        textFlow.addEventFilter(KeyEvent.KEY_TYPED,   this::handleTypedCharacter);
        textFlow.setOnMousePressed(this::startMouseSelection);
        textFlow.setOnMouseDragged(this::extendMouseSelection);
        textFlow.setOnMouseReleased(e -> {
            if (!hasSelection()) clearSelection();
            refreshEditor(caretPos);
        });

        AnchorPane editorPane = new AnchorPane(textFlow, presence);
        presence.layoutXProperty().bind(textFlow.layoutXProperty());
        presence.layoutYProperty().bind(textFlow.layoutYProperty());
        editorPane.setStyle("-fx-background-color: white;");
        AnchorPane.setTopAnchor(textFlow, 0.0);
        AnchorPane.setLeftAnchor(textFlow, 0.0);
        AnchorPane.setRightAnchor(textFlow, 0.0);
        AnchorPane.setBottomAnchor(textFlow, 0.0);

        textFlow.focusedProperty().addListener((obs, oldVal, focused) ->
                editorPane.setStyle(focused
                        ? "-fx-background-color: white; -fx-border-color: #3498db; -fx-border-width: 2;"
                        : "-fx-background-color: white; -fx-border-color: transparent; -fx-border-width: 2;"
                )
        );

        ScrollPane scroll = new ScrollPane(editorPane);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(false);
        scroll.setStyle(
                "-fx-background: white; " +
                        "-fx-background-color: white; " +
                        "-fx-border-color: transparent;"
        );
        HBox.setHgrow(scroll, Priority.ALWAYS);

        // ── Right panel — Active Users ───────────────────────────────
        Label usersTitle = new Label("Active Users");
        usersTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #2c3e50;");

        usersListBox = new VBox(6);
        usersListBox.setPadding(new Insets(4, 0, 4, 0));

        ScrollPane usersScroll = new ScrollPane(usersListBox);
        usersScroll.setFitToWidth(true);
        usersScroll.setStyle("-fx-background-color: transparent; -fx-border-color: transparent;");
        VBox.setVgrow(usersScroll, Priority.ALWAYS);

        VBox usersPanel = new VBox(10, usersTitle, usersScroll);
        usersPanel.setPadding(new Insets(12));
        usersPanel.setPrefWidth(180);
        usersPanel.setMinWidth(180);
        usersPanel.setMaxWidth(180);
        usersPanel.setStyle(
                "-fx-background-color: #f8f9fa; " +
                        "-fx-border-color: #dee2e6; " +
                        "-fx-border-width: 0 0 0 1;"
        );

        refreshUsersList();

        HBox editorRow = new HBox(scroll, usersPanel);
        HBox.setHgrow(scroll, Priority.ALWAYS);
        VBox.setVgrow(editorRow, Priority.ALWAYS);

        scroll.viewportBoundsProperty().addListener((obs, oldVal, newVal) ->
                editorPane.setMinHeight(newVal.getHeight())
        );

        // ── Status bar ───────────────────────────────────────────────
        Label statusBar = new Label(readOnlyMode ? "Connected as: " + username + "  (viewer)"
                : "Connected as: " + username + "  |  Editor code: " + editorSessionId + "  |  Viewer code: " + viewerSessionId);
        statusBar.setStyle("-fx-font-size: 11px; -fx-text-fill: #888; -fx-padding: 4 12 4 12;");
        HBox bottomBar = new HBox(statusBar);
        bottomBar.setStyle("-fx-background-color: #f1f1f1; -fx-border-color: #ddd; -fx-border-width: 1 0 0 0;");

        VBox root = new VBox(topBar, toolbar, editorRow, bottomBar);
        VBox.setVgrow(editorRow, Priority.ALWAYS);

        Scene scene = new Scene(root, 900, 600);
        primaryStage.setScene(scene);
        primaryStage.setMinWidth(600);
        primaryStage.setMinHeight(400);

        Platform.runLater(() -> {
            textFlow.requestFocus();
            refreshEditor(0);
        });
    }

    // ─────────────────────────────────────────────────────────────────
    //  KEY HANDLING
    // ─────────────────────────────────────────────────────────────────

    private void handleSpecialKeyPress(KeyEvent event) {
        if (suppressListener || applyingRemote || readOnlyMode) return;
        if (controller == null) return;
        if (!ensureCurrentBlockAvailable()) return;

        KeyCode code    = event.getCode();
        boolean shift   = event.isShiftDown();
        boolean ctrl    = event.isControlDown() || event.isMetaDown();

        // ── Alt+Up / Alt+Down — move the current block ───────────────
        if (event.isAltDown() && (code == KeyCode.UP || code == KeyCode.DOWN)) {
            moveCurrentBlock(code == KeyCode.UP ? -1 : 1);
            event.consume();
            return;
        }

        // ── UP / DOWN — caret to the previous / next line (a block holds up to 10 lines) ──
        if (code == KeyCode.UP || code == KeyCode.DOWN) {
            clearSelection();
            String text = blockText(currentBlockId);
            int start = lineStart(text, caretPos), col = caretPos - start;
            if (code == KeyCode.UP && start > 0) {                          // previous line, same block
                int prevStart = lineStart(text, start - 1);
                caretPos = Math.min(prevStart + col, start - 1);
            } else if (code == KeyCode.DOWN && lineEnd(text, caretPos) < text.length()) {   // next line, same block
                int nextStart = lineEnd(text, caretPos) + 1;
                caretPos = Math.min(nextStart + col, lineEnd(text, nextStart));
            } else {                                                        // last / first line of the neighbour block
                List<BlockNode> bl = controller.getDocument().getVisibleBlocks();
                int j = bl.indexOf(controller.getDocument().findBlock(currentBlockId)) + (code == KeyCode.UP ? -1 : 1);
                if (j >= 0 && j < bl.size()) {
                    currentBlockId = bl.get(j).id;
                    String t = blockText(currentBlockId);
                    int s = (code == KeyCode.UP) ? lineStart(t, t.length()) : 0;
                    caretPos = Math.min(s + col, lineEnd(t, s));
                }
            }
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── Ctrl+H — Find / Replace All ──────────────────────────────
        if (ctrl && code == KeyCode.H) {
            showReplaceDialog();
            event.consume();
            return;
        }

        // ── Ctrl+A — Select all in current block ─────────────────────
        if (ctrl && code == KeyCode.A) {
            selectAll();
            event.consume();
            return;
        }

        // ── Ctrl+C — Copy ────────────────────────────────────────────
        if (ctrl && code == KeyCode.C) {
            copySelection();
            event.consume();
            return;
        }

        // ── Ctrl+X — Cut ─────────────────────────────────────────────
        if (ctrl && code == KeyCode.X) {
            copySelection();
            deleteSelection();
            event.consume();
            return;
        }

        // ── Ctrl+V — Paste ───────────────────────────────────────────
        if (ctrl && code == KeyCode.V) {
            pasteFromClipboard();
            event.consume();
            return;
        }


    //  UNDO (Ctrl+Z)
        if (ctrl && code == KeyCode.Z) {
            sendAll(controller.undo());
            afterHistoryAction();
            event.consume();
            return;
        }

    // ─────────────────────────────────────────────────────────────────
    //  REDO (Ctrl+Y)
    // ─────────────────────────────────────────────────────────────────
        if (ctrl && code == KeyCode.Y) {
            sendAll(controller.redo());
            afterHistoryAction();
            event.consume();
            return;
        }
        // ── ENTER ────────────────────────────────────────────────────
        if (code == KeyCode.ENTER) {
            if (hasSelection()) deleteSelection();

            int blockSize = controller.getDocument()
                    .findBlock(currentBlockId)
                    .CharacterCRDT
                    .getVisibleCharacters()
                    .size();

            // Enter = new line inside the block (new block when it is full); Ctrl+Enter = split block here
            sendAll(ctrl ? controller.localSplitBlock(currentBlockId, caretPos)
                         : controller.localEnter(currentBlockId, caretPos));
            currentBlockId = controller.getResultBlockId();
            caretPos = controller.getResultCaret();
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── BACKSPACE ────────────────────────────────────────────────
        if (code == KeyCode.BACK_SPACE) {
            if (hasSelection()) {
                deleteSelection();
                event.consume();
                return;
            }

            if (caretPos > 0) {
                List<Outgoing> outs = controller.localDeleteChar(currentBlockId, caretPos);
                if (!outs.isEmpty()) {
                    caretPos--;
                    sendAll(outs);
                }
                refreshEditor(caretPos);
                event.consume();
                return;
            }

            // caretPos == 0: merge with previous block
            List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();
            int currentIndex = -1;
            for (int i = 0; i < blocks.size(); i++) {
                if (blocks.get(i).id.equals(currentBlockId)) { currentIndex = i; break; }
            }
            if (currentIndex > 0) {
                BlockId previousBlockId = blocks.get(currentIndex - 1).id;
                int previousSize = blocks.get(currentIndex - 1)
                        .CharacterCRDT.getVisibleCharacters().size();

                sendAll(controller.localMergeWithPrevious(currentBlockId));
                currentBlockId = previousBlockId;
                caretPos = previousSize;
                refreshEditor(caretPos);
            }
            event.consume();
            return;
        }

        // ── DELETE ───────────────────────────────────────────────────
        if (code == KeyCode.DELETE) {
            if (hasSelection()) {
                deleteSelection();
                event.consume();
                return;
            }
            sendAll(controller.localDeleteChar(currentBlockId, caretPos + 1));
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── LEFT arrow ───────────────────────────────────────────────
        if (code == KeyCode.LEFT) {
            if (!shift) clearSelection();

            if (caretPos > 0) {
                if (shift) extendSelection(caretPos - 1, currentBlockId);
                caretPos--;
            } else {
                List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();
                for (int i = 0; i < blocks.size(); i++) {
                    if (blocks.get(i).id.equals(currentBlockId) && i > 0) {
                        BlockNode prev = blocks.get(i - 1);
                        int newPos = prev.CharacterCRDT.getVisibleCharacters().size();
                        if (shift) extendSelection(newPos, prev.id);
                        currentBlockId = prev.id;
                        caretPos = newPos;
                        break;
                    }
                }
            }
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── RIGHT arrow ──────────────────────────────────────────────
        if (code == KeyCode.RIGHT) {
            int size = controller.getDocument()
                    .findBlock(currentBlockId)
                    .CharacterCRDT.getVisibleCharacters().size();

            if (!shift) clearSelection();

            if (caretPos < size) {
                if (shift) extendSelection(caretPos + 1, currentBlockId);
                caretPos++;
            } else {
                List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();
                for (int i = 0; i < blocks.size(); i++) {
                    if (blocks.get(i).id.equals(currentBlockId) && i < blocks.size() - 1) {
                        BlockNode next = blocks.get(i + 1);
                        if (shift) extendSelection(0, next.id);
                        currentBlockId = next.id;
                        caretPos = 0;
                        break;
                    }
                }
            }
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── HOME — jump to start of the line ─────────────────────────
        if (code == KeyCode.HOME) {
            int home = lineStart(blockText(currentBlockId), caretPos);
            if (!shift) clearSelection();
            else extendSelection(home, currentBlockId);
            caretPos = home;
            refreshEditor(caretPos);
            event.consume();
            return;
        }

        // ── END — jump to end of the line ────────────────────────────
        if (code == KeyCode.END) {
            int size = lineEnd(blockText(currentBlockId), caretPos);
            if (!shift) clearSelection();
            else extendSelection(size, currentBlockId);
            caretPos = size;
            refreshEditor(caretPos);
            event.consume();
        }

    }

    // line helpers: a block's visible text may contain '\n' (up to 10 lines per block)
    private String blockText(BlockId id) {
        BlockNode b = controller.getDocument().findBlock(id);
        return b == null ? "" : b.CharacterCRDT.getText();
    }

    private static int lineStart(String t, int pos) {
        pos = Math.max(0, Math.min(pos, t.length()));
        return t.lastIndexOf('\n', pos - 1) + 1;
    }

    private static int lineEnd(String t, int pos) {
        pos = Math.max(0, Math.min(pos, t.length()));
        int e = t.indexOf('\n', pos);
        return e < 0 ? t.length() : e;
    }

    /** dir -1 = up, +1 = down: MOVE op to just after the target neighbour (null = top). */
    private void moveCurrentBlock(int dir) {
        if (readOnlyMode || controller == null || currentBlockId == null) return;
        List<BlockNode> bl = controller.getDocument().getVisibleBlocks();
        int i = bl.indexOf(controller.getDocument().findBlock(currentBlockId));
        if (i < 0) return;
        BlockId after;
        if (dir < 0) {
            if (i == 0) return;
            after = (i == 1) ? null : bl.get(i - 2).id;
        } else {
            if (i >= bl.size() - 1) return;
            after = bl.get(i + 1).id;
        }
        clearSelection();
        sendAll(controller.localMoveBlock(currentBlockId, after));
        refreshEditor(caretPos);
    }

    private void handleTypedCharacter(KeyEvent event) {
        if (suppressListener || applyingRemote || readOnlyMode) return;
        if (controller == null) return;
        if (!ensureCurrentBlockAvailable()) return;

        // ── Block Ctrl/Meta combos — handled in handleSpecialKeyPress ──
        if (event.isControlDown() || event.isMetaDown()) {
            event.consume();
            return;
        }

        String ch = event.getCharacter();
        if (ch == null || ch.isEmpty()) return;

        char c = ch.charAt(0);
        if (c == '\b' || c == 127 || c == '\r' || c == '\n') {
            event.consume();
            return;
        }

        if (hasSelection()) deleteSelection();

        sendAll(controller.localInsertChar(currentBlockId, caretPos, c, isBold, isItalic));

        caretPos++;
        refreshEditor(caretPos);
        event.consume();
    }

    // ─────────────────────────────────────────────────────────────────
    //  SELECTION HELPERS
    // ─────────────────────────────────────────────────────────────────

    /** Returns true if a valid selection exists. */
    private boolean hasSelection() {
        return selectionStart >= 0 && selectionEnd > selectionStart
                && selectionBlockId != null;
    }

    /** Clear any active selection. */
    private void clearSelection() {
        selectionStart         = -1;
        selectionEnd           = -1;
        selectionBlockId       = null;
        selectionAnchorPos     = -1;
        selectionAnchorBlockId = null;
    }

    /**
     * Called when the caret moves with Shift held.
     * Starts a selection if none exists, or extends the existing one.
     * Only same-block selection is supported.
     */
    private void extendSelection(int newCaretPos, BlockId newBlockId) {
        // Only support same-block for now
        if (!newBlockId.equals(currentBlockId)) return;

        if (selectionAnchorBlockId == null) {
            // First extension: anchor is where we were
            selectionAnchorPos     = caretPos;
            selectionAnchorBlockId = currentBlockId;
        }

        selectionBlockId = currentBlockId;

        if (newCaretPos >= selectionAnchorPos) {
            selectionStart = selectionAnchorPos;
            selectionEnd   = newCaretPos;
        } else {
            selectionStart = newCaretPos;
            selectionEnd   = selectionAnchorPos;
        }
    }

    /** Select every character in the current block. */
    private void selectAll() {
        int size = controller.getDocument()
                .findBlock(currentBlockId)
                .CharacterCRDT.getVisibleCharacters().size();
        selectionBlockId       = currentBlockId;
        selectionAnchorBlockId = currentBlockId;
        selectionAnchorPos     = 0;
        selectionStart         = 0;
        selectionEnd           = size;
        caretPos               = size;
        refreshEditor(caretPos);
    }

    /**
     * Copy the selected text to the system clipboard.
     */
    private void copySelection() {
        if (!hasSelection()) return;

        List<CharacterNode> visible = controller.getDocument()
                .findBlock(selectionBlockId)
                .CharacterCRDT.getVisibleCharacters();

        StringBuilder sb = new StringBuilder();
        List<ClipboardCharacter> copied = new ArrayList<>();
        for (int i = selectionStart; i < selectionEnd && i < visible.size(); i++) {
            CharacterNode node = visible.get(i);
            sb.append(node.value);
            copied.add(new ClipboardCharacter(node.value, node.bold, node.italic, node.author));
        }

        internalClipboard = List.copyOf(copied);
        ClipboardContent content = new ClipboardContent();
        content.putString(sb.toString());
        Clipboard.getSystemClipboard().setContent(content);
    }
    /**
     * Delete all characters in the current selection via CRDT operations,
     * then clear the selection and move the caret to selectionStart.
     */
    private void deleteSelection() {
        if (!hasSelection()) return;

        // Delete from end to start so indices stay valid
        sendAll(controller.localDeleteRange(selectionBlockId, selectionStart, selectionEnd));

        caretPos       = selectionStart;
        currentBlockId = selectionBlockId;
        clearSelection();
        refreshEditor(caretPos);
    }

    /**
     * Paste plain text from the system clipboard at the current caret position.
     * If there is a selection it is deleted first.
     */
    private void pasteFromClipboard() {
        String text = Clipboard.getSystemClipboard().getString();
        if (text == null || text.isEmpty()) return;

        if (hasSelection()) deleteSelection();

        if (!internalClipboard.isEmpty() && text.equals(internalClipboardText())) {
            StringBuilder bufferedText = new StringBuilder();
            List<Boolean> bold = new ArrayList<>();
            List<Boolean> italic = new ArrayList<>();
            List<Integer> authors = new ArrayList<>();
            for (ClipboardCharacter character : internalClipboard) {
                bufferedText.append(character.value);
                bold.add(character.bold);
                italic.add(character.italic);
                authors.add(character.author);
            }
            sendAll(controller.localPasteText(currentBlockId, caretPos, bufferedText.toString(),
                    bold, italic, authors));
        } else {
            sendAll(controller.localPasteText(currentBlockId, caretPos, text, isBold, isItalic));
        }
        currentBlockId = controller.getResultBlockId();
        caretPos = controller.getResultCaret();

        refreshEditor(caretPos);
    }

    private String internalClipboardText() {
        StringBuilder text = new StringBuilder();
        for (ClipboardCharacter character : internalClipboard) text.append(character.value);
        return text.toString();
    }


    private void exportToTxtFile() {
        if (controller == null) return;

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export Document");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text Files", "*.txt"));
        chooser.setInitialFileName("document.txt");

        java.io.File file = chooser.showSaveDialog(primaryStage);
        if (file == null) return;

        String serialized = serializeDocumentWithFormatting();
        try {
            Files.writeString(file.toPath(), serialized, StandardCharsets.UTF_8);
            setStatus("● Exported " + file.getName() + " locally", "#27ae60");
        } catch (IOException ex) {
            setStatus("● Export failed", "#e74c3c");
        }
    }

    private void importFromTxtFile() {
        if (controller == null || readOnlyMode) return;

        FileChooser chooser = new FileChooser();
        chooser.setTitle("Import Document");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text Files", "*.txt"));

        java.io.File file = chooser.showOpenDialog(primaryStage);
        if (file == null) return;

        try {
            String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            applyImportedDocument(content);
            refreshEditor(0);
            setStatus("● Imported " + file.getName(), "#27ae60");
        } catch (IOException ex) {
            setStatus("● Import failed", "#e74c3c");
        }
    }

    private String serializeDocumentWithFormatting() {
        StringBuilder out = new StringBuilder();
        List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();
        for (int b = 0; b < blocks.size(); b++) {
            boolean bold = false;
            boolean italic = false;
            List<CharacterNode> chars = blocks.get(b).CharacterCRDT.getVisibleCharacters();
            for (CharacterNode node : chars) {
                if (node.bold != bold) { out.append(node.bold ? "<b>" : "</b>"); bold = node.bold; }
                if (node.italic != italic) { out.append(node.italic ? "<i>" : "</i>"); italic = node.italic; }
                out.append(escapeTextChar(node.value));
            }
            if (italic) out.append("</i>");
            if (bold) out.append("</b>");
            if (b < blocks.size() - 1) out.append('\n');
        }
        return out.toString();
    }

    /** Import = delete all blocks + build the new text, all as ordinary ops sent to the server (no SNAPSHOT). */
    private void applyImportedDocument(String serialized) {
        sendAll(controller.localReplaceAll(serialized));
        currentBlockId = controller.getResultBlockId();
        caretPos = 0;
        clearSelection();
    }

    private String escapeTextChar(char c) {
        if (c == '<') return "&lt;";
        if (c == '>') return "&gt;";
        if (c == '&') return "&amp;";
        return String.valueOf(c);
    }

    // ─────────────────────────────────────────────────────────────────
    //  REFRESH EDITOR
    // ─────────────────────────────────────────────────────────────────

    private void refreshEditor(int pos) {
        suppressListener = true;
        caretPos = pos;
        if (authorsMode) updateSortedAuthors();

        textFlow.getChildren().clear();

        List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();

        for (int b = 0; b < blocks.size(); b++) {
            BlockNode block   = blocks.get(b);
            List<CharacterNode> visible = block.CharacterCRDT.getVisibleCharacters();
            boolean isCurrentBlock = block.id.equals(currentBlockId);
            boolean isSelBlock     = block.id.equals(selectionBlockId);

            for (int i = 0; i < visible.size(); i++) {
                // Draw caret before this character if caret is here
                if (isCurrentBlock && i == caretPos) {
                    textFlow.getChildren().add(makeCaret());
                }

                CharacterNode node     = visible.get(i);
                boolean       selected = isSelBlock && hasSelection()
                        && i >= selectionStart && i < selectionEnd;

                Text t = new Text(String.valueOf(node.value));
                final int charIndex = i;
                final BlockId bId = block.id;
                t.setCursor(javafx.scene.Cursor.TEXT);
                t.setUserData(new MousePosition(bId, charIndex));
                t.setFont(Font.font(
                        "Consolas",
                        node.bold   ? FontWeight.BOLD   : FontWeight.NORMAL,
                        node.italic ? FontPosture.ITALIC : FontPosture.REGULAR,
                        15
                ));

                if (selected && node.value != '\n') {
                    t.setFill(Color.WHITE);
                    t.setStyle("-fx-background-color: #3498db;");

                    javafx.scene.layout.StackPane highlight = new javafx.scene.layout.StackPane(t);
                    highlight.setStyle("-fx-background-color: #3498db; -fx-background-radius: 2;");
                    highlight.setUserData(new MousePosition(bId, charIndex));
                    textFlow.getChildren().add(highlight);
                } else {
                    t.setFill(Color.web(authorsMode ? authorColor(node.author) : "#2d3436"));
                    textFlow.getChildren().add(t);
                }
            }

            // Caret at end of block
            if (isCurrentBlock && caretPos >= visible.size()) {
                textFlow.getChildren().add(makeCaret());
            }
            Text endZone = new Text(" ");
            final BlockId bId = block.id;
            final int endPos = visible.size();
            endZone.setUserData(new MousePosition(bId, endPos));
            textFlow.getChildren().add(endZone);

            if (b < blocks.size() - 1) {
                textFlow.getChildren().add(new Text("\n"));
            }
        }

        suppressListener = false;
        if (!suppressCursorAnnouncement) {
            announceCursorPosition();
        }
    }

    private void startMouseSelection(MouseEvent event) {
            if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            MousePosition position = mousePositionAt(event.getX(), event.getY());
            if (position == null) return;

            clearSelection();
            currentBlockId = position.blockId;
            caretPos = position.caretPos;
            selectionAnchorBlockId = position.blockId;
            selectionAnchorPos = position.caretPos;
            selectionBlockId = position.blockId;
            selectionStart = position.caretPos;
            selectionEnd = position.caretPos;
            textFlow.requestFocus();
            event.consume();
        }

        private void extendMouseSelection(MouseEvent event) {
            if (!event.isPrimaryButtonDown()
                    || selectionAnchorBlockId == null) return;
            MousePosition position = mousePositionAt(event.getX(), event.getY());
            if (position == null || !position.blockId.equals(selectionAnchorBlockId)) return;

            caretPos = position.caretPos;
            extendSelection(position.caretPos, position.blockId);
            refreshEditor(caretPos);
            event.consume();
        }

        private MousePosition mousePositionAt(double x, double y) {
            MousePosition nearest = null;
            double nearestDistance = Double.MAX_VALUE;
            for (javafx.scene.Node node : textFlow.getChildren()) {
                if (node instanceof javafx.scene.layout.StackPane) {
                    node = ((javafx.scene.layout.StackPane) node).getChildren().get(0);
                }
                if (!(node instanceof Text) || !(node.getUserData() instanceof MousePosition)) continue;

                javafx.geometry.Bounds bounds = node.getBoundsInParent();
                if (bounds.contains(x, y)) {
                    MousePosition position = (MousePosition) node.getUserData();
                    if (position.caretPos < controller.getDocument()
                            .findBlock(position.blockId).CharacterCRDT.getVisibleCharacters().size()) {
                        double midpoint = bounds.getMinX() + bounds.getWidth() / 2;
                        return x > midpoint
                                ? new MousePosition(position.blockId, position.caretPos + 1)
                                : position;
                    }
                    return position;
                }

                double dx = x < bounds.getMinX() ? bounds.getMinX() - x
                        : x > bounds.getMaxX() ? x - bounds.getMaxX() : 0;
                double dy = y < bounds.getMinY() ? bounds.getMinY() - y
                        : y > bounds.getMaxY() ? y - bounds.getMaxY() : 0;
                double distance = dx * dx + dy * dy;
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = (MousePosition) node.getUserData();
                }
            }
            return nearest;
    }


    // Use the laid-out glyphs so presence never changes wrapping or hit testing.
    private void drawPresence(Pane layer, TextFlow flow) {
        layer.getChildren().clear();
        for (RemoteCursor cursor : remoteCursors.values()) {
            Color color = Color.web(cursor.color);
            javafx.geometry.Bounds caret = null;
            for (javafx.scene.Node node : flow.getChildren()) {
                if (!(node.getUserData() instanceof MousePosition pos)
                        || !pos.blockId.equals(cursor.blockId)) continue;
                var bounds = node.getBoundsInParent();
                if (pos.caretPos == cursor.caretPos) caret = bounds;
                if (pos.caretPos >= cursor.start && pos.caretPos < cursor.end) {
                    var shade = new javafx.scene.shape.Rectangle(bounds.getMinX(), bounds.getMinY(),
                            bounds.getWidth(), bounds.getHeight());
                    shade.setFill(color.deriveColor(0, 1, 1, 0.26));
                    layer.getChildren().add(shade);
                }
            }
            if (caret == null) continue;
            double x = caret.getMinX(), y = caret.getMinY();
            var line = new javafx.scene.shape.Rectangle(x, y, 2, caret.getHeight());
            line.setFill(color);
            Text name = new Text(cursor.username.replaceAll("[\\p{Cntrl}]", " "));
            name.setFont(Font.font("Consolas", FontWeight.BOLD, 11));
            name.setFill(Color.WHITE);
            double width = Math.min(flow.getWidth(), name.getLayoutBounds().getWidth() + 10);
            double left = Math.max(0, Math.min(x, flow.getWidth() - width));
            var badge = new javafx.scene.shape.Rectangle(left, y - 17, width, 17);
            badge.setArcWidth(6);
            badge.setArcHeight(6);
            badge.setFill(color.darker());
            name.relocate(left + 5, y - 16);
            name.setClip(new javafx.scene.shape.Rectangle(0, -20, Math.max(0, width - 8), 40));
            layer.getChildren().addAll(line, badge, name);
        }
    }

    private void refreshEditorWithoutBroadcast() {
        boolean prev = suppressCursorAnnouncement;
        suppressCursorAnnouncement = true;
        try {
            refreshEditor(caretPos);
        } finally {
            suppressCursorAnnouncement = prev;
        }
    }

    private void announceCursorPosition() {
        if (clientConnection == null || !clientConnection.isConnected() || currentBlockId == null) return;
        boolean active = hasSelection() && currentBlockId.equals(selectionBlockId);
        clientConnection.sendCursor(currentBlockId.toString(), caretPos,
                active ? selectionStart : 0, active ? selectionEnd : 0);
    }

    private void refreshEditor() {
        refreshEditor(caretPos);
    }

    private javafx.scene.shape.Rectangle makeCaret() {
        javafx.scene.shape.Rectangle r = new javafx.scene.shape.Rectangle(2, 18);
        r.setFill(Color.web("#0984e3"));

        javafx.animation.FadeTransition blink =
                new javafx.animation.FadeTransition(javafx.util.Duration.millis(500), r);
        blink.setFromValue(1.0);
        blink.setToValue(0.0);
        blink.setCycleCount(javafx.animation.Animation.INDEFINITE);
        blink.setAutoReverse(true);
        blink.play();

        return r;
    }

    // ─────────────────────────────────────────────────────────────────
    //  BOLD / ITALIC TOGGLE
    // ─────────────────────────────────────────────────────────────────

    private void toggleBold() {
        if (applyFormatToSelection(Operation.Attr.BOLD)) return;
        isBold = !isBold;
        boldBtn.setStyle(toolbarBtnStyle(isBold) + "-fx-font-weight: bold;");
    }

    private void toggleItalic() {
        if (applyFormatToSelection(Operation.Attr.ITALIC)) return;
        isItalic = !isItalic;
        italicBtn.setStyle(toolbarBtnStyle(isItalic) + "-fx-font-style: italic;");
    }

    /**
     * With a selection: B/I applies to the selected characters. The toggle is resolved here to an explicit
     * true/false (every selected char already has it -> false, otherwise true); one FORMAT op per char, one undo entry.
     * @return true if a selection was formatted (typing-mode toggle then stays unchanged)
     */
    private boolean applyFormatToSelection(Operation.Attr attr) {
        if (readOnlyMode || controller == null || !hasSelection()) return false;
        BlockNode block = controller.getDocument().findBlock(selectionBlockId);
        if (block == null || block.deleted) return false;
        List<CharacterNode> visible = block.CharacterCRDT.getVisibleCharacters();
        int from = Math.max(0, selectionStart);
        int to = Math.min(selectionEnd, visible.size());
        if (from >= to) return false;
        boolean all = true;
        for (int i = from; i < to; i++) {
            CharacterNode n = visible.get(i);
            if (!(attr == Operation.Attr.BOLD ? n.bold : n.italic)) { all = false; break; }
        }
        sendAll(controller.localFormatRange(selectionBlockId, from, to, attr, !all));
        refreshEditor(caretPos);
        return true;
    }

    // ─────────────────────────────────────────────────────────────────
    //  ACTIVE USERS PANEL
    // ─────────────────────────────────────────────────────────────────

    /** Distinct authors of every char in the document (deleted ones too), so every client ranks them the same way. */
    private void updateSortedAuthors() {
        TreeSet<Integer> set = new TreeSet<>();
        for (BlockNode b : controller.getDocument().getAllBlocksInOrder()) {
            for (CharacterNode n : b.CharacterCRDT.getAllNodes()) set.add(n.author);
        }
        List<Integer> now = new ArrayList<>(set);
        boolean changed = !now.equals(sortedAuthors);
        sortedAuthors = now;
        if (changed) refreshUsersList();                  // legend follows the author set
    }

    /** palette[rank of the author among the sorted distinct authors % palette size] */
    private String authorColor(int author) {
        int rank = Math.max(0, sortedAuthors.indexOf(author));
        return AUTHOR_PALETTE[rank % AUTHOR_PALETTE.length];
    }

    private void refreshUsersList() {
        if (usersListBox == null) return;
        usersListBox.getChildren().clear();
        for (Map.Entry<Integer, String[]> entry : activeUsers.entrySet()) {
            usersListBox.getChildren().add(makeUserRow(entry.getValue()[0], entry.getValue()[1], entry.getKey() == userId));
        }
        if (authorsMode) {
            Label legend = new Label("Authors (text colors)");
            legend.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-padding: 8 0 0 0;");
            usersListBox.getChildren().add(legend);
            for (int a : sortedAuthors) {
                String name = knownNames.containsKey(a) ? knownNames.get(a) : "User " + a;
                usersListBox.getChildren().add(makeUserRow(name, authorColor(a), a == userId));
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────
    //  FIND / REPLACE ALL (bonus 2.3)
    // ─────────────────────────────────────────────────────────────────

    private void showReplaceDialog() {
        if (readOnlyMode || controller == null) return;
        TextField findField = new TextField();
        findField.setPromptText("Find...");
        TextField replaceField = new TextField();
        replaceField.setPromptText("Replace with...");
        CheckBox matchCase = new CheckBox("Match case");
        Label note = new Label("Matches inside one line/block only.");
        note.setStyle("-fx-font-size: 11px; -fx-text-fill: #888;");

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Find / Replace");
        dialog.setHeaderText("Replace all matches in the document");
        VBox box = new VBox(8, new Label("Find"), findField, new Label("Replace with"), replaceField, matchCase, note);
        box.setPadding(new Insets(10));
        dialog.getDialogPane().setContent(box);
        ButtonType replaceAll = new ButtonType("Replace All", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(replaceAll, ButtonType.CLOSE);

        Optional<ButtonType> res = dialog.showAndWait();
        if (res.isPresent() && res.get() == replaceAll && !findField.getText().isEmpty()) {
            sendAll(controller.localReplaceAllText(findField.getText(), replaceField.getText(), matchCase.isSelected()));
            clearSelection();
            BlockNode cb = controller.getDocument().findBlock(currentBlockId);
            int len = cb == null ? 0 : cb.CharacterCRDT.getVisibleCharacters().size();
            refreshEditor(Math.min(caretPos, len));
            setStatus("● Replaced " + controller.getLastReplaceCount() + " match(es)", "#27ae60");
        }
    }

    private HBox makeUserRow(String name, String color, boolean isSelf) {
        javafx.scene.shape.Circle dot = new javafx.scene.shape.Circle(7);
        dot.setFill(Color.web(color));

        Label nameLabel = new Label(name);
        nameLabel.setStyle("-fx-font-size: 13px;");

        if (isSelf) {
            nameLabel.setText(name + " (you)");
            nameLabel.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");
        }

        HBox row = new HBox(8, dot, nameLabel);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(4, 8, 4, 8));
        row.setStyle("-fx-background-color: white; -fx-background-radius: 6;");
        return row;
    }

    // ─────────────────────────────────────────────────────────────────
    //  PUBLIC API — called by networking layer
    // ─────────────────────────────────────────────────────────────────

    public void onRemoteOperationReceived(BlockId blockId, Operation op) {
        Platform.runLater(() -> {
            applyingRemote = true;
            controller.applyRemoteCharOperation(blockId, op);

            BlockNode caretBlock = controller.getDocument().findBlock(currentBlockId);
            if (caretBlock == null || caretBlock.deleted) {
                ensureCurrentBlockAvailable();
            } else {
                int size = caretBlock.CharacterCRDT.getVisibleCharacters().size();
                caretPos = Math.min(caretPos, size);
            }

            refreshEditor(caretPos);
            applyingRemote = false;
        });
    }

    public void onRemoteBlockOperationReceived(BlockOperation op) {
        Platform.runLater(() -> {
            controller.applyRemoteBlockOperation(op);
            ensureCurrentBlockAvailable();
            refreshEditor();
        });
    }

    public void onUserJoined(int joinedUserId, String joinedUsername, String color) {
        Platform.runLater(() -> {
            activeUsers.put(joinedUserId, new String[]{joinedUsername, color});
            knownNames.put(joinedUserId, joinedUsername);
            refreshUsersList();
            setStatus("● " + joinedUsername + " joined", "#27ae60");
        });
    }

    public void onUserLeft(int leftUserId) {
        Platform.runLater(() -> {
            String[] left = activeUsers.remove(leftUserId);
            remoteCursors.remove(leftUserId);
            refreshUsersList();
            refreshEditorWithoutBroadcast();
            setStatus("● " + (left == null ? "A user" : left[0]) + " left", "#e67e22");
        });
    }


    public void onDisconnected() {
        Platform.runLater(() -> setStatus("● Disconnected", "#e74c3c"));
    }

    public void onConnected() {
        Platform.runLater(() -> setStatus("● Connected", "#27ae60"));
    }

    public void onSessionAccepted(String role, String docId, String name, String editorCode, String viewerCode, String color) {
        Platform.runLater(() -> {
            if (color != null && !color.isBlank()) userColor = color;       // server-assigned cursor color
            activeUsers.put(userId, new String[]{username, userColor});
            readOnlyMode = "VIEWER".equalsIgnoreCase(role);
            sessionId = docId;
            docName = (name == null || name.isBlank()) ? "Untitled Document" : name;
            editorSessionId = readOnlyMode ? "" : editorCode;
            viewerSessionId = readOnlyMode ? "" : viewerCode;
            if (pendingJoinFlow) {
                pendingJoinFlow = false;
                showEditorScreen();
            }
        });
    }

    public void onDocumentRenamed(String name) {
        Platform.runLater(() -> {
            docName = name;
            primaryStage.setTitle("Editor — " + docName + " | " + username);
            setStatus("● Document renamed to: " + name, "#3498db");
        });
    }

    public void onDocumentList(List<String[]> docs) {
        Platform.runLater(() -> {
            if (docs.isEmpty()) {
                new Alert(Alert.AlertType.INFORMATION, "The server has no saved documents yet.").showAndWait();
                return;
            }
            List<String> choices = new ArrayList<>();
            for (String[] d : docs) choices.add(d[1]);
            ChoiceDialog<String> dialog = new ChoiceDialog<>(choices.get(0), choices);
            dialog.setTitle("Open File");
            dialog.setHeaderText("Open a document as editor");
            dialog.setContentText("Choose a document:");
            dialog.getDialogPane().setPrefWidth(480);
            Optional<String> pick = dialog.showAndWait();
            if (pick.isPresent()) {
                TextInputDialog codeDialog = new TextInputDialog();
                codeDialog.setTitle("Open File");
                codeDialog.setHeaderText("Enter the editor code for " + pick.get());
                codeDialog.setContentText("Editor code:");
                Optional<String> code = codeDialog.showAndWait();
                if (code.isPresent() && !code.get().trim().isEmpty()) {
                    initializeSession(pendingOpenUser, "OPEN", code.get().trim(), pendingOpenUrl);
                }
            }
        });
    }

    public void onConnectionFailed(String message) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.ERROR);
            alert.setTitle("Connection failed");
            alert.setHeaderText("Cannot reach the server");
            alert.setContentText(message);
            alert.showAndWait();
            activeUsers.clear();
            remoteCursors.clear();
            showEntryChoiceScreen();
        });
    }

    public void onSessionDeleted() {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("Session closed");
            alert.setHeaderText("This session was deleted");
            alert.setContentText("The document session was deleted by an editor. Both clients have been disconnected.");
            alert.showAndWait();
            if (clientConnection != null) clientConnection.disconnect();
            activeUsers.clear();
            remoteCursors.clear();
            showEntryChoiceScreen();
        });
    }

    public void onRemoteCursorUpdated(int remoteUserId, String uname, String color, String blockIdValue, int remoteCaretPos, int start, int end) {
        if (remoteUserId == userId) return;
        BlockId parsed;
        try {
            parsed = BlockId.fromString(blockIdValue);
        } catch (Exception e) {
            return;
        }
        Platform.runLater(() -> {
            remoteCursors.put(remoteUserId, new RemoteCursor(uname, color, parsed, remoteCaretPos, start, end));
            refreshEditorWithoutBroadcast();
        });
    }

    public void onRemoteDocumentSnapshotReceived(BlockCRDT snapshot) {
        if (snapshot == null) return;
        Platform.runLater(() -> {
            controller.loadDocument(snapshot);
            ensureCurrentBlockAvailable();
            refreshEditorWithoutBroadcast();
            setStatus("● Synced with server", "#3498db");
        });
    }

    public void onSessionJoinRejected(String reason) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.ERROR);
            alert.setTitle("Session not found");
            alert.setHeaderText("Unable to join session");
            alert.setContentText(reason == null || reason.isBlank()
                    ? "There is no session with this ID."
                    : reason);
            alert.showAndWait();
            if (clientConnection != null) clientConnection.disconnect();
            activeUsers.clear();
            String rememberedUser = username == null ? "" : username;
            showJoinSessionScreen(rememberedUser, lastJoinAttemptedId, "Wrong session ID. Please re-enter a valid copied ID.");
        });
    }

    // ─────────────────────────────────────────────────────────────────
    //  GETTERS
    // ─────────────────────────────────────────────────────────────────

    public String  getSessionId()      { return sessionId; }
    public String  getUsername()       { return username; }
    public String  getUserColor()      { return userColor; }
    public int     getUserId()         { return userId; }
    public BlockId getCurrentBlockId() { return currentBlockId; }
    public CollaborativeDocumentController getController() { return controller; }
    public void setReadOnlyMode(boolean readOnlyMode) { this.readOnlyMode = readOnlyMode; }

    // ─────────────────────────────────────────────────────────────────
    //  HELPERS
    // ─────────────────────────────────────────────────────────────────


    private boolean ensureCurrentBlockAvailable() {
        if (controller == null) return false;

        BlockNode current = (currentBlockId == null) ? null : controller.getDocument().findBlock(currentBlockId);
        if (current != null && !current.deleted) {
            int size = current.CharacterCRDT.getVisibleCharacters().size();
            caretPos = Math.max(0, Math.min(caretPos, size));
            return true;
        }

        List<BlockNode> blocks = controller.getDocument().getVisibleBlocks();
        if (!blocks.isEmpty()) {
            currentBlockId = blocks.get(0).id;
            caretPos = Math.min(caretPos, blocks.get(0).CharacterCRDT.getVisibleCharacters().size());
            clearSelection();
            return true;
        }

        currentBlockId = controller.createFirstBlock();
        sendAll(controller.takeQueued());
        caretPos = 0;
        clearSelection();
        return currentBlockId != null;
    }

    /** Send ops in order. */
    private void sendAll(List<Outgoing> outs) {
        if (outs == null || clientConnection == null || !clientConnection.isConnected()) return;
        for (Outgoing o : outs) {
            if (o.kind == Outgoing.Kind.CHAR) clientConnection.sendOperation(o.charOp, o.blockId);
            else clientConnection.sendBlockOperation(o.blockOp, o.blockId);
        }
    }

    private void afterHistoryAction() {
        BlockId rb = controller.getResultBlockId();
        if (rb != null) {
            BlockNode n = controller.getDocument().findBlock(rb);
            if (n != null && !n.deleted) currentBlockId = rb;
        }
        ensureCurrentBlockAvailable();
        refreshEditor(caretPos);
    }

    private void setStatus(String text, String hexColor) {
        if (statusLabel != null) {
            statusLabel.setText(text);
            statusLabel.setStyle("-fx-text-fill: " + hexColor + "; -fx-font-size: 12px;");
        }
    }

    private String toolbarBtnStyle(boolean active) {
        return active
                ? "-fx-background-color: #3498db; -fx-text-fill: white; " +
                "-fx-font-size: 13px; -fx-min-width: 32px; -fx-min-height: 28px; " +
                "-fx-background-radius: 4; -fx-cursor: hand;"
                : "-fx-background-color: white; -fx-text-fill: #333; " +
                "-fx-border-color: #ccc; -fx-border-radius: 4; " +
                "-fx-font-size: 13px; -fx-min-width: 32px; -fx-min-height: 28px; " +
                "-fx-background-radius: 4; -fx-cursor: hand;";
    }


    private void copyToClipboard(String value) {
        if (value == null || value.isBlank()) return;
        ClipboardContent content = new ClipboardContent();
        content.putString(value);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private String randomColor(int seed) {
        String[] colors = {
                "#e74c3c", "#3498db", "#2ecc71", "#9b59b6",
                "#f39c12", "#1abc9c", "#e67e22", "#34495e"
        };
        return colors[Math.abs(seed) % colors.length];
    }

    private boolean isNonPrintable(KeyCode code) {
        return code == KeyCode.SHIFT   || code == KeyCode.CONTROL ||
                code == KeyCode.ALT    || code == KeyCode.META     ||
                code == KeyCode.CAPS   || code == KeyCode.TAB      ||
                code == KeyCode.ESCAPE || code == KeyCode.UP       ||
                code == KeyCode.DOWN   || code == KeyCode.LEFT     ||
                code == KeyCode.RIGHT  || code == KeyCode.HOME     ||
                code == KeyCode.END    || code == KeyCode.PAGE_UP  ||
                code == KeyCode.PAGE_DOWN || code.isFunctionKey();
    }
}
