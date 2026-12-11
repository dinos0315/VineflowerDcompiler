
package app.vineflower;

import java.util.Collection;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.geometry.Insets;
import javafx.scene.control.Label;

import javafx.util.Duration;

import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

public class JavaCodeArea extends CodeArea {

    private boolean darkTheme;

    private final PauseTransition highlightingDelay =
            new PauseTransition(Duration.millis(100));

    private static final Pattern PATTERN = Pattern.compile(
        "(?<COMMENT>//[^\\n]*|/\\*(?s:.*?)\\*/)"
        + "|(?<TEXTBLOCK>\"\"\"(?s:.*?)\"\"\")"
        + "|(?<STRING>\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')"
        + "|(?<ANNOTATION>@[A-Za-z_$][\\w$]*)"
        + "|(?<KEYWORD>\\b(abstract|assert|boolean|break|byte|case|catch|char|class|const|continue|default|do|double|else|enum|exports|extends|final|finally|float|for|if|implements|import|instanceof|int|interface|long|module|native|new|open|opens|package|permits|private|protected|provides|public|record|requires|return|sealed|short|static|strictfp|super|switch|synchronized|this|throw|throws|to|transient|transitive|try|uses|var|void|volatile|while|with|yield|non-sealed)\\b)"
        + "|(?<LITERAL>\\b(true|false|null)\\b)"
        + "|(?<NUMBER>\\b(?:0[xX][0-9a-fA-F_]+(?:\\.[0-9a-fA-F_]*)?(?:[pP][+-]?[\\d_]+)?[fFdDlL]?|0[bB][01_]+[lL]?|\\d[\\d_]*(?:\\.[\\d_]*)?(?:[eE][+-]?[\\d_]+)?[fFdDlL]?)\\b)"
        + "|(?<PAREN>[(){}\\[\\]])"
        + "|(?<OPERATOR>[-=<>!~?:&|+*/%^-]+)"
    );

    public JavaCodeArea() {

        setEditable(false);
        setWrapText(false);

        setParagraphGraphicFactory(paragraphIndex -> {

            Label number =
                    new Label(Integer.toString(paragraphIndex + 1));

            number.getStyleClass().add("line-number");

            number.setAlignment(Pos.TOP_RIGHT);

            number.setMinWidth(38);
            number.setPrefWidth(38);
            number.setMaxWidth(38);

            number.setPadding(
                    new Insets(0, 7, 0, 0)
            );

            styleLineNumber(number);

            return number;
        });

        // 입력이 멈춘 뒤 구문 강조 실행
        highlightingDelay.setOnFinished(event ->
                setStyleSpans(
                        0,
                        computeHighlighting(getText())
                )
        );

        textProperty().addListener(
                (obs, oldText, newText) -> {

                    highlightingDelay.stop();

                    highlightingDelay.playFromStart();
                }
        );
    }

    public void setDarkTheme(boolean darkTheme) {

        this.darkTheme = darkTheme;

        lookupAll(".line-number").forEach(node -> {

            if (node instanceof Label label) {
                styleLineNumber(label);
            }
        });
    }

    private void styleLineNumber(Label label) {

        label.getStyleClass().removeAll(
                "gutter-light",
                "gutter-dark"
        );

        label.getStyleClass().add(
                darkTheme ? "gutter-dark" : "gutter-light"
        );
    }

    private static StyleSpans<Collection<String>>
    computeHighlighting(String text) {

        Matcher matcher = PATTERN.matcher(text);

        int lastEnd = 0;

        StyleSpansBuilder<Collection<String>> builder =
                new StyleSpansBuilder<>();

        while (matcher.find()) {

            String style;

            if (matcher.group("COMMENT") != null) {
                style = "comment";

            } else if (matcher.group("TEXTBLOCK") != null) {
                style = "string";

            } else if (matcher.group("STRING") != null) {
                style = "string";

            } else if (matcher.group("ANNOTATION") != null) {
                style = "annotation";

            } else if (matcher.group("KEYWORD") != null) {
                style = "keyword";

            } else if (matcher.group("LITERAL") != null) {
                style = "literal";

            } else if (matcher.group("NUMBER") != null) {
                style = "number";

            } else if (matcher.group("PAREN") != null) {
                style = "paren";

            } else {
                style = "operator";
            }

            builder.add(
                    Collections.emptyList(),
                    matcher.start() - lastEnd
            );

            builder.add(
                    Collections.singleton(style),
                    matcher.end() - matcher.start()
            );

            lastEnd = matcher.end();
        }

        builder.add(
                Collections.emptyList(),
                text.length() - lastEnd
        );

        return builder.create();
    }
}
