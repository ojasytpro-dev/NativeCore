#include "editor.h"

#include <QFontDatabase>
#include <QPaintEvent>
#include <QPainter>
#include <QRegularExpression>
#include <QSyntaxHighlighter>
#include <QTextBlock>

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
        rule(R"(\b(import|export|from|const|let|var|function|return|async|await|if|else|type|interface|class|extends|new|throw|try|catch|for|of|default|as)\b)", "#cb9dfa");
        rule(R"(\b(\d+(\.\d+)?|true|false|null|undefined)\b)", "#e6b681");
        rule(R"((?<=<)/?[A-Za-z][\w.]*)", "#6ecbd2");
        rule(R"(//[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)", "#9ac783");
    }
protected:
    void highlightBlock(const QString &text) override {
        for (const auto &[pattern, color] : rules) {
            auto matches = pattern.globalMatch(text);
            while (matches.hasNext()) {
                const auto match = matches.next();
                setFormat(match.capturedStart(), match.capturedLength(),
                          match.captured().startsWith("//") ? QColor("#777f8c") : color);
            }
        }
    }
private:
    QList<std::pair<QRegularExpression, QColor>> rules;
    void rule(const QString &pattern, const char *color) { rules.append({QRegularExpression(pattern), QColor(color)}); }
};
}

Editor::Editor(QString relativePath, const QString &text, QWidget *parent)
    : QPlainTextEdit(parent), path(std::move(relativePath)), gutter(new Gutter(this)),
      windowsNewlines(text.contains(QStringLiteral("\r\n"))), hasBom(text.startsWith(QChar(0xfeff))) {
    auto mono = QFontDatabase::systemFont(QFontDatabase::FixedFont);
    mono.setPointSize(10);
    setFont(mono);
    setTabStopDistance(fontMetrics().horizontalAdvance(' ') * 4);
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
    if (QRegularExpression(R"(\.(tsx?|jsx?|[cm]js|json|kt|kts|java|cpp|h|rs|css)$)", QRegularExpression::CaseInsensitiveOption).match(path).hasMatch())
        new SourceHighlighter(document());
}

QString Editor::serializedText() const {
    auto text = toPlainText();
    if (windowsNewlines) text.replace(QStringLiteral("\n"), QStringLiteral("\r\n"));
    if (hasBom) text.prepend(QChar(0xfeff));
    return text;
}

int Editor::gutterWidth() const {
    return 16 + fontMetrics().horizontalAdvance('9') * qMax(2, int(QString::number(blockCount()).size()));
}

void Editor::resizeEvent(QResizeEvent *event) {
    QPlainTextEdit::resizeEvent(event);
    const auto rect = contentsRect();
    gutter->setGeometry(rect.x(), rect.y(), gutterWidth(), rect.height());
}

void Editor::paintLineNumbers(QPaintEvent *event) {
    QPainter painter(gutter);
    painter.fillRect(event->rect(), QColor("#20242b"));
    auto block = firstVisibleBlock();
    int top = qRound(blockBoundingGeometry(block).translated(contentOffset()).top());
    while (block.isValid() && top <= event->rect().bottom()) {
        const int height = qRound(blockBoundingRect(block).height());
        if (block.isVisible() && top + height >= event->rect().top()) {
            painter.setPen(block == textCursor().block() ? QColor("#cad2df") : QColor("#818998"));
            painter.drawText(0, top, gutter->width() - 7, fontMetrics().height(),
                             Qt::AlignRight, QString::number(block.blockNumber() + 1));
        }
        block = block.next();
        top += height;
    }
}
