#pragma once

#include <QWidget>

class Editor;
class QLabel;
class QPushButton;
class QStackedWidget;
class QTabBar;

class EditorWorkspace final : public QWidget {
    Q_OBJECT
public:
    explicit EditorWorkspace(QWidget *parent = nullptr);

    Editor *openEditor(const QString &relativePath, const QString &content);
    bool focusIfOpen(const QString &relativePath);
    Editor *currentEditor() const;
    int count() const;
    int currentIndex() const;
    Editor *editorAt(int index) const;
    int indexOf(Editor *editor) const;

    void closeTab(int index);
    void closeCurrentTab();
    void clearAll();
    void setSwitching(bool switching);
    void setWorkspaceOpen(bool open);

signals:
    void openWorkspaceRequested();
    void cursorInfoChanged(const QString &text);
    void tabCountChanged(int count);
    void tabCloseRequested(int index);
    void closeRequested(Editor *editor, int index);

private:
    void updateActiveView();
    void updateBreadcrumb(const QString &relativePath);
    QString cursorTextFor(const Editor *editor) const;

    QTabBar *m_tabBar;
    QWidget *m_breadcrumbBar;
    QLabel *m_breadcrumbIcon;
    QLabel *m_breadcrumbText;
    QStackedWidget *m_stack;
    QWidget *m_emptyState;
    QLabel *m_emptyTitle = nullptr;
    QLabel *m_emptySubtitle = nullptr;
    QPushButton *m_emptyOpenButton = nullptr;
    bool m_switching = false;
};
