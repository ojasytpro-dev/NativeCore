#include "editor.h"

#include <QFontDatabase>
#include <QPaintEvent>
#include <QPainter>
#include <QPalette>
#include <QRegularExpression>
#include <QSettings>
#include <QSyntaxHighlighter>
#include <QTextBlock>
#include <QTextCursor>

namespace {
class Gutter : public QWidget {
public:
    explicit Gutter(Editor *editor) : QWidget(editor), editor(editor) {}
    void paintEvent(QPaintEvent *event) override { editor->paintLineNumbers(event); }
private:
    Editor *editor;
};

class SourceHighlighter : public QSyntaxHighlighter {
public:
    explicit SourceHighlighter(QTextDocument *document) : QSyntaxHighlighter(document) {
        rule(R"([A-Za-z_]\w*(?=\s*\())", "#56A8F5");
        rule(R"(\b(import|export|from|const|let|var|function|return|async|await|if|else|type|interface|class|extends|new|throw|try|catch|for|of|default|as|true|false|null|undefined)\b)", "#CF8E6D");
        rule(R"(\b\d+(\.\d+)?\b)", "#2AACB8");
        rule(R"((?<=<)/?[A-Za-z][\w.]*)", "#D5B778");
        rule(R"(//[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)", "#6AAB73");
    }
protected:
    void highlightBlock(const QString &text) override {
        for (const auto &[pattern, color] : rules) {
            auto matches = pattern.globalMatch(text);
            while (matches.hasNext()) {
                const auto match = matches.next();
                if (match.captured().startsWith(QLatin1String("//"))) {
                    QTextCharFormat commentFmt;
                    commentFmt.setForeground(QColor(QStringLiteral("#7A7E85")));
                    commentFmt.setFontItalic(true);
                    setFormat(match.capturedStart(), match.capturedLength(), commentFmt);
                } else {
                    setFormat(match.capturedStart(), match.capturedLength(), color);
                }
            }
        }
    }
private:
    QList<std::pair<QRegularExpression, QColor>> rules;
    void rule(const QString &pattern, const char *color) { rules.append({QRegularExpression(pattern), QColor(color)}); }
};

bool isBracket(QChar ch) {
    return ch == QLatin1Char('(') || ch == QLatin1Char(')') ||
           ch == QLatin1Char('[') || ch == QLatin1Char(']') ||
           ch == QLatin1Char('{') || ch == QLatin1Char('}');
}
}

Editor::Editor(QString relativePath, const QString &text, QWidget *parent)
    : QPlainTextEdit(parent), path(std::move(relativePath)), gutter(new Gutter(this)),
      windowsNewlines(text.contains(QStringLiteral("\r\n"))), hasBom(text.startsWith(QChar(0xfeff))) {
    auto mono = QFontDatabase::systemFont(QFontDatabase::FixedFont);
    mono.setFamilies({QStringLiteral("JetBrains Mono"),
                      QStringLiteral("Cascadia Code"),
                      QStringLiteral("Consolas"),
                      mono.family()});
    mono.setStyleHint(QFont::Monospace);
    QSettings settings(QStringLiteral("NativeCore"), QStringLiteral("NativeCore"));
    mono.setPixelSize(qBound(11, settings.value(QStringLiteral("editor/fontSize"), 13).toInt(), 20));
    setFont(mono);

    QPalette pal = palette();
    pal.setColor(QPalette::Base, QColor(QStringLiteral("#1B1D21")));
    pal.setColor(QPalette::Text, QColor(QStringLiteral("#D5D9DE")));
    setPalette(pal);

    setFrameShape(QFrame::NoFrame);
    document()->setDocumentMargin(12);
    setTabStopDistance(fontMetrics().horizontalAdvance(QLatin1Char(' ')) * 4);
    setLineWrapMode(QPlainTextEdit::NoWrap);
    setPlainText(hasBom ? text.sliced(1) : text);
    document()->setModified(false);
    setViewportMargins(gutterWidth(), 0, 0, 0);

    connect(this, &Editor::blockCountChanged, this, [this] { setViewportMargins(gutterWidth(), 0, 0, 0); });
    connect(this, &Editor::updateRequest, this, [this](const QRect &rect, int dy) {
        if (dy) gutter->scroll(0, dy);
        else gutter->update(0, rect.y(), gutter->width(), rect.height());
        if (rect.contains(viewport()->rect())) setViewportMargins(gutterWidth(), 0, 0, 0);
    });
    connect(this, &Editor::cursorPositionChanged, this, [this] {
        updateExtraSelections();
        gutter->update();
    });

    if (QRegularExpression(R"(\.(tsx?|jsx?|[cm]js|json|kt|kts|java|cpp|h|rs|css)$)", QRegularExpression::CaseInsensitiveOption).match(path).hasMatch())
        new SourceHighlighter(document());

    updateExtraSelections();
}

QString Editor::serializedText() const {
    auto text = toPlainText();
    if (windowsNewlines) text.replace(QStringLiteral("\n"), QStringLiteral("\r\n"));
    if (hasBom) text.prepend(QChar(0xfeff));
    return text;
}

void Editor::setEditorFontSize(int pixels) {
    QFont updated = font();
    updated.setPixelSize(qBound(11, pixels, 20));
    setFont(updated);
    setTabStopDistance(fontMetrics().horizontalAdvance(QLatin1Char(' ')) * 4);
    setViewportMargins(gutterWidth(), 0, 0, 0);
    gutter->update();
}

int Editor::gutterWidth() const {
    return 26 + fontMetrics().horizontalAdvance(QLatin1Char('9')) * qMax(2, int(QString::number(blockCount()).size()));
}

void Editor::resizeEvent(QResizeEvent *event) {
    QPlainTextEdit::resizeEvent(event);
    const auto rect = contentsRect();
    gutter->setGeometry(rect.x(), rect.y(), gutterWidth(), rect.height());
}

void Editor::paintLineNumbers(QPaintEvent *event) {
    QPainter painter(gutter);
    painter.fillRect(event->rect(), QColor(QStringLiteral("#1B1D21")));

    const int dividerX = gutter->width() - 1;
    painter.setPen(QColor(QStringLiteral("#383B41")));
    painter.drawLine(dividerX, event->rect().top(), dividerX, event->rect().bottom());

    const int currentBlock = textCursor().blockNumber();
    const int lineHeight = fontMetrics().height();
    auto block = firstVisibleBlock();
    int top = qRound(blockBoundingGeometry(block).translated(contentOffset()).top());
    while (block.isValid() && top <= event->rect().bottom()) {
        const int height = qRound(blockBoundingRect(block).height());
        if (block.isVisible() && top + height >= event->rect().top()) {
            const bool isCurrent = (block.blockNumber() == currentBlock);
            painter.setPen(QColor(isCurrent ? QStringLiteral("#E7EDF4") : QStringLiteral("#687481")));
            painter.drawText(0, top, gutter->width() - 13, lineHeight,
                             Qt::AlignRight | Qt::AlignVCenter,
                             QString::number(block.blockNumber() + 1));
        }
        block = block.next();
        top += height;
    }
}

void Editor::updateExtraSelections() {
    QList<QTextEdit::ExtraSelection> selections;

    if (!isReadOnly()) {
        QTextEdit::ExtraSelection lineSelection;
        lineSelection.format.setBackground(QColor(QStringLiteral("#282A31")));
        lineSelection.format.setProperty(QTextFormat::FullWidthSelection, true);
        lineSelection.cursor = textCursor();
        lineSelection.cursor.clearSelection();
        selections.append(lineSelection);
    }

    const QTextDocument *doc = document();
    const int maxPos = doc->characterCount() - 1;
    const int pos = textCursor().position();
    auto charAtSafe = [doc, maxPos](int p) -> QChar {
        return (p >= 0 && p < maxPos) ? doc->characterAt(p) : QChar();
    };

    int bracketPos = -1;
    if (isBracket(charAtSafe(pos))) {
        bracketPos = pos;
    } else if (isBracket(charAtSafe(pos - 1))) {
        bracketPos = pos - 1;
    }

    if (bracketPos >= 0) {
        const int matchPos = findMatchingBracket(bracketPos);
        if (matchPos >= 0) {
            auto makeBracketSelection = [this](int p) {
                QTextEdit::ExtraSelection sel;
                sel.format.setBackground(QColor(QStringLiteral("#2E436E")));
                sel.format.setForeground(QColor(QStringLiteral("#92B8FF")));
                sel.format.setFontWeight(QFont::DemiBold);
                QTextCursor c = textCursor();
                c.setPosition(p);
                c.movePosition(QTextCursor::NextCharacter, QTextCursor::KeepAnchor);
                sel.cursor = c;
                return sel;
            };
            selections.append(makeBracketSelection(bracketPos));
            selections.append(makeBracketSelection(matchPos));
        }
    }

    setExtraSelections(selections);
}

int Editor::findMatchingBracket(int pos) const {
    const QTextDocument *doc = document();
    const int maxPos = doc->characterCount() - 1;
    if (pos < 0 || pos >= maxPos) return -1;

    const QChar target = doc->characterAt(pos);
    QChar match;
    int dir = 0;
    if (target == QLatin1Char('(')) { match = QLatin1Char(')'); dir = 1; }
    else if (target == QLatin1Char('[')) { match = QLatin1Char(']'); dir = 1; }
    else if (target == QLatin1Char('{')) { match = QLatin1Char('}'); dir = 1; }
    else if (target == QLatin1Char(')')) { match = QLatin1Char('('); dir = -1; }
    else if (target == QLatin1Char(']')) { match = QLatin1Char('['); dir = -1; }
    else if (target == QLatin1Char('}')) { match = QLatin1Char('{'); dir = -1; }
    else return -1;

    int depth = 0;
    QTextBlock block = doc->findBlock(pos);
    int offsetInBlock = pos - block.position();

    if (dir > 0) {
        while (block.isValid()) {
            const QString text = block.text();
            for (int i = offsetInBlock; i < int(text.size()); ++i) {
                const QChar c = text.at(i);
                if (c == target) {
                    ++depth;
                } else if (c == match) {
                    --depth;
                    if (depth == 0) return block.position() + i;
                }
            }
            block = block.next();
            offsetInBlock = 0;
        }
    } else {
        while (block.isValid()) {
            const QString text = block.text();
            const int start = qMin(offsetInBlock, int(text.size()) - 1);
            for (int i = start; i >= 0; --i) {
                const QChar c = text.at(i);
                if (c == target) {
                    ++depth;
                } else if (c == match) {
                    --depth;
                    if (depth == 0) return block.position() + i;
                }
            }
            block = block.previous();
            if (block.isValid()) offsetInBlock = int(block.text().size()) - 1;
        }
    }

    return -1;
}
