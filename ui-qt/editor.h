#pragma once

#include <QPlainTextEdit>

class Editor final : public QPlainTextEdit {
    Q_OBJECT
public:
    Editor(QString relativePath, const QString &text, QWidget *parent = nullptr);
    const QString path;
    QString serializedText() const;
    void paintLineNumbers(QPaintEvent *event);

protected:
    void resizeEvent(QResizeEvent *event) override;

private:
    QWidget *gutter;
    bool windowsNewlines;
    bool hasBom;
    int gutterWidth() const;
};
