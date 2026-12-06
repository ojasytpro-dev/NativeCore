#pragma once

#include <QPlainTextEdit>

class Editor final : public QPlainTextEdit {
    Q_OBJECT
public:
    Editor(QString relativePath, const QString &text, QWidget *parent = nullptr);
    const QString path;
    QString serializedText() const;
    void setEditorFontSize(int pixels);
    void paintLineNumbers(QPaintEvent *event);

protected:
    void resizeEvent(QResizeEvent *event) override;

private:
    void updateExtraSelections();
    int findMatchingBracket(int pos) const;

    QWidget *gutter;
    bool windowsNewlines;
    bool hasBom;
    int gutterWidth() const;
};
