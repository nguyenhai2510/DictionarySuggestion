
package com.dictionary.dictionarysuggestion.controller;

import com.dictionary.dictionarysuggestion.model.Word;
import com.dictionary.dictionarysuggestion.service.DictionaryService;
import com.dictionary.dictionarysuggestion.service.PronunciationService;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class DictionaryController {

    private final DictionaryService service;
    private final PronunciationService pronunciationService = new PronunciationService();
    private final Label pronunciationLabel = new Label("Select a word to see its pronunciation.");
    private final Button playButton = new Button("Listen");
    private CompletableFuture<?> pronunciationRequest;
    private long selectionVersion;
    private URI audioUri;
    private PronunciationService.Pronunciation pronunciation;
    private MediaPlayer player;
    private Path audioFile;
    private long playbackVersion;
    private String pronunciationText;

    private final TableView<Word> table = new TableView<>();
    private final ListView<Word> suggestions = new ListView<>();

    private final TextField searchField = new TextField();
    private final TextField englishField = new TextField();
    private final TextField meaningField = new TextField();

    private final Label statusLabel = new Label();

    public DictionaryController(DictionaryService service) {
        this.service = service;
    }

    public Pane createView() {

        // Tiêu đề
        Label title = new Label("English - Vietnamese Dictionary");
        title.setStyle(
                "-fx-font-size: 24px;" +
                        "-fx-font-weight: bold;" +
                        "-fx-text-fill: #1e293b;"
        );

        Label subtitle = new Label(
                "Dictionary Management & Word Suggestion"
        );

        subtitle.setStyle("-fx-text-fill: #64748b;");

        VBox header = new VBox(5, title, subtitle);

        // Tìm kiếm
        searchField.setPromptText(
                "Search English words... (e.g. app)"
        );

        searchField.setPrefHeight(40);

        suggestions.setPrefHeight(145);

        suggestions.setPlaceholder(
                new Label("Enter a prefix to see suggestions")
        );

        searchField.textProperty().addListener(
                (obs, oldValue, newValue) -> updateSuggestions(newValue)
        );

        suggestions.getSelectionModel().selectedItemProperty().addListener((obs, oldWord, selected) -> {
            if (selected != null) {
                table.getSelectionModel().select(selected);
                table.scrollTo(selected);
            }
        });

        // Bảng từ vựng
        TableColumn<Word, String> englishColumn =
                new TableColumn<>("English");

        englishColumn.setCellValueFactory(data ->
                new javafx.beans.property.SimpleStringProperty(
                        data.getValue().getEnglishWord()
                )
        );

        TableColumn<Word, String> meaningColumn =
                new TableColumn<>("Vietnamese Meaning");

        meaningColumn.setCellValueFactory(data ->
                new javafx.beans.property.SimpleStringProperty(
                        data.getValue().getVietnameseMeaning()
                )
        );

        englishColumn.setPrefWidth(230);
        meaningColumn.setPrefWidth(420);

        table.getColumns().addAll(englishColumn, meaningColumn);
        table.setColumnResizePolicy(
                TableView.CONSTRAINED_RESIZE_POLICY
        );

        table.setPrefHeight(260);

        table.getSelectionModel()
                .selectedItemProperty()
                .addListener((obs, oldWord, selected) -> {
                    if (selected != null) {
                        englishField.setText(
                                selected.getEnglishWord()
                        );

                        meaningField.setText(
                                selected.getVietnameseMeaning()
                        );
                    }
                    loadPronunciation(selected);
                });

        playButton.setDisable(true);
        playButton.setOnAction(event -> playPronunciation());
        pronunciationLabel.setWrapText(true);
        HBox pronunciationRow = new HBox(12, pronunciationLabel, playButton);

        // Form quản lý
        englishField.setPromptText("English word");
        meaningField.setPromptText("Vietnamese meaning");

        englishField.setPrefWidth(220);
        meaningField.setPrefWidth(380);

        HBox inputRow = new HBox(
                10, englishField, meaningField
        );

        Button addButton = new Button("Add Word");
        Button editButton = new Button("Update Meaning");
        Button deleteButton = new Button("Delete Word");
        Button clearButton = new Button("Clear");

        addButton.setOnAction(e -> addWord());
        editButton.setOnAction(e -> updateWord());
        deleteButton.setOnAction(e -> deleteWord());

        clearButton.setOnAction(e -> {
            englishField.clear();
            meaningField.clear();
            table.getSelectionModel().clearSelection();
            suggestions.getSelectionModel().clearSelection();
        });

        HBox buttonRow = new HBox(
                10,
                addButton,
                editButton,
                deleteButton,
                clearButton
        );

        addButton.setStyle(
                "-fx-background-color: #2563eb;" +
                        "-fx-text-fill: white;"
        );

        editButton.setStyle(
                "-fx-background-color: #059669;" +
                        "-fx-text-fill: white;"
        );

        deleteButton.setStyle(
                "-fx-background-color: #dc2626;" +
                        "-fx-text-fill: white;"
        );

        statusLabel.setStyle("-fx-text-fill: #475569;");

        VBox root = new VBox(
                10,
                header,
                new Label("Search & Suggestions"),
                searchField,
                suggestions,
                new Label("Dictionary Entries"),
                table,
                pronunciationRow,
                new Label("Manage Vocabulary"),
                inputRow,
                buttonRow,
                statusLabel
        );

        root.setPadding(new Insets(22));
        root.setStyle("-fx-background-color: #f8fafc;");

        refreshTable();

        return root;
    }

    private void loadPronunciation(Word selected) {
        long version = ++selectionVersion;
        if (pronunciationRequest != null) pronunciationRequest.cancel(true);
        stopAudio();
        audioUri = null;
        pronunciation = null;
        playButton.setDisable(true);
        if (selected == null) {
            pronunciationLabel.setText("Select a word to see its pronunciation.");
            return;
        }
        pronunciationLabel.setText("Loading pronunciation for " + selected.getEnglishWord() + "...");
        pronunciationRequest = pronunciationService.lookup(selected.getEnglishWord())
                .whenComplete((result, error) -> Platform.runLater(() -> {
                    if (version != selectionVersion) return;
                    if (error != null) {
                        Throwable cause = error;
                        while (cause.getCause() != null) cause = cause.getCause();
                        pronunciationLabel.setText(cause instanceof PronunciationService.WordNotFoundException
                                ? "Word not found in pronunciation service."
                                : "Pronunciation unavailable. Check your connection and try again.");
                        return;
                    }
                    audioUri = result.audio();
                    pronunciation = result;
                    if (audioUri != null) pronunciationService.prepareAudio(result);
                    playButton.setDisable(audioUri == null);
                    String ipa = result.phonetic() == null ? "IPA unavailable" : result.phonetic();
                    pronunciationText = selected.getEnglishWord() + ": " + ipa
                            + (audioUri == null ? " (audio unavailable)" : "");
                    pronunciationLabel.setText(pronunciationText);
                }));
    }

    private void playPronunciation() {
        if (audioUri == null) return;
        stopAudio();
        long version = playbackVersion;
        playButton.setDisable(true);
        pronunciationLabel.setText(pronunciationText + " — Loading audio...");
        pronunciationService.prepareAudio(pronunciation).thenApplyAsync(bytes -> {
            Path file = null;
            try {
                file = Files.createTempFile("dictionary-pronunciation-", ".mp3");
                file.toFile().deleteOnExit();
                Files.write(file, bytes);
                return file;
            } catch (IOException ex) {
                deleteAudioFile(file);
                throw new java.util.concurrent.CompletionException(ex);
            }
        }).whenComplete((file, error) -> Platform.runLater(() -> {
            if (version != playbackVersion) {
                deleteAudioFile(file);
                return;
            }
            playButton.setDisable(false);
            if (error != null) {
                pronunciationLabel.setText(pronunciationText + " — Audio download failed. Check your connection and retry.");
                return;
            }
            audioFile = file;
            startAudio(file);
        }));
    }

    private void startAudio(Path file) {
        try {
            Media media = new Media(file.toUri().toString());
            MediaPlayer current = new MediaPlayer(media);
            player = current;
            Runnable onError = () -> {
                if (player == current) {
                    pronunciationLabel.setText(pronunciationText + " — Unable to play audio. Check your audio device.");
                    stopAudio();
                }
            };
            media.setOnError(onError);
            current.setOnError(onError);
            current.setOnPlaying(() -> pronunciationLabel.setText(pronunciationText + " — Playing..."));
            current.setOnEndOfMedia(() -> {
                pronunciationLabel.setText(pronunciationText);
                stopAudio();
            });
            current.play();
        } catch (RuntimeException ex) {
            pronunciationLabel.setText(pronunciationText + " — Unable to play audio. Check your audio device.");
            stopAudio();
        }
    }

    private void stopAudio() {
        playbackVersion++;
        if (player != null) {
            player.dispose();
            player = null;
        }
        deleteAudioFile(audioFile);
        audioFile = null;
    }

    private void deleteAudioFile(Path file) {
        if (file != null) {
            try { Files.deleteIfExists(file); } catch (IOException ignored) { file.toFile().deleteOnExit(); }
        }
    }

    public void close() {
        selectionVersion++;
        if (pronunciationRequest != null) pronunciationRequest.cancel(true);
        stopAudio();
    }

    private void refreshTable() {
        table.setItems(FXCollections.observableArrayList(
                service.getAllWords()
        ));

        statusLabel.setText(
                "Total words: " + service.getAllWords().size()
        );
    }

    private void updateSuggestions(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            suggestions.getItems().clear();
            return;
        }

        try {
            List<Word> result =
                    service.suggestWords(prefix, 10);

            suggestions.setItems(
                    FXCollections.observableArrayList(result)
            );
        } catch (IllegalArgumentException ex) {
            suggestions.getItems().clear();
        }
    }

    private void addWord() {
        try {
            service.addWord(
                    englishField.getText(),
                    meaningField.getText()
            );

            service.save();
            refreshTable();
            updateSuggestions(searchField.getText());

            showInfo("Word added successfully!");

        } catch (IllegalArgumentException | IOException ex) {
            showError(ex.getMessage());
        }
    }


    private void updateWord() {
        try {
            String english = englishField.getText().trim();
            String meaning = meaningField.getText().trim();

            // 1. Cập nhật dữ liệu trong HashMap
            service.updateMeaning(english, meaning);

            // 2. Lưu dữ liệu xuống CSV
            service.save();

            // 3. Làm mới bảng
            refreshTable();
            table.refresh();

            // 4. Làm mới danh sách gợi ý
            updateSuggestions(searchField.getText());

            // 5. Chọn lại từ vừa cập nhật
            Word updatedWord = service.findWord(english);

            table.getSelectionModel().select(updatedWord);
            table.scrollTo(updatedWord);

            // 6. Thông báo
            showInfo("Updated successfully!");

        } catch (IllegalArgumentException | IOException ex) {
            showError(ex.getMessage());
        }
    }


    private void deleteWord() {
        try {
            boolean deleted =
                    service.deleteWord(englishField.getText());

            if (!deleted) {
                showError("Word not found!");
                return;
            }

            service.save();
            refreshTable();
            updateSuggestions(searchField.getText());

            englishField.clear();
            meaningField.clear();

            showInfo("Word deleted successfully!");

        } catch (IllegalArgumentException | IOException ex) {
            showError(ex.getMessage());
        }
    }

    private void showInfo(String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("Success");
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private void showError(String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Error");
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }
}
