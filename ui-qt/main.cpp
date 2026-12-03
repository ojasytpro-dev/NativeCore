#include "main_window.h"

#include <QApplication>
#include <QNetworkProxy>
#include <QPalette>

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    app.setApplicationName("NativeCore");
    app.setApplicationVersion("0.2.0");
    app.setOrganizationName("NativeCore");
    QNetworkProxy::setApplicationProxy(QNetworkProxy::NoProxy);
    app.setStyle("Fusion");
    QPalette palette;
    palette.setColor(QPalette::Window, QColor("#22262d"));
    palette.setColor(QPalette::WindowText, QColor("#dbe1eb"));
    palette.setColor(QPalette::Base, QColor("#181c23"));
    palette.setColor(QPalette::AlternateBase, QColor("#1d222a"));
    palette.setColor(QPalette::Text, QColor("#dbe1eb"));
    palette.setColor(QPalette::Button, QColor("#2b313a"));
    palette.setColor(QPalette::ButtonText, QColor("#dbe1eb"));
    palette.setColor(QPalette::Highlight, QColor("#294558"));
    palette.setColor(QPalette::HighlightedText, QColor("#ffffff"));
    palette.setColor(QPalette::ToolTipBase, QColor("#2b313a"));
    palette.setColor(QPalette::ToolTipText, QColor("#dbe1eb"));
    app.setPalette(palette);
    app.setStyleSheet(R"(
        QMainWindow::separator, QSplitter::handle { background: #22262d; width: 5px; height: 5px; }
        QDockWidget::title { text-align: left; background: #262c35; padding: 6px; border-bottom: 1px solid #343d4b; }
        QToolBar { border: none; spacing: 4px; padding: 4px; }
        QStatusBar { border-top: 1px solid #343d4b; padding: 1px 6px; }
        QStatusBar QLabel { padding: 1px 8px; color: #aeb9c7; }
        QTabWidget::pane { border: 1px solid #343d4b; background: #1d222a; }
        QTabBar::tab { background: #22262d; padding: 6px 12px; border-bottom: 2px solid transparent; }
        QTabBar::tab:selected { color: #edf3fb; background: #2b313a; border-bottom: 2px solid #57c6e4; }
        QTabBar::tab:hover, QToolButton:hover, QPushButton:hover { background: #343d4b; }
        QTreeView, QTreeWidget, QPlainTextEdit { border: none; }
        QTreeView::item, QTreeWidget::item { min-height: 22px; }
        QLineEdit, QComboBox, QPushButton { border: 1px solid #414b58; border-radius: 4px; padding: 4px 7px; }
        QLineEdit:focus, QComboBox:focus, QPushButton:focus { border-color: #57c6e4; }
        QLabel#emptyTitle { font-size: 16px; color: #aeb9c7; padding: 0 0 8px; }
        QVideoWidget { background: #101217; }
    )");
    MainWindow window;
    window.show();
    return app.exec();
}
