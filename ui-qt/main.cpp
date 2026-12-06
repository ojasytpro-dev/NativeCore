#include "main_window.h"

#include <QApplication>
#include <QCommandLineOption>
#include <QCommandLineParser>
#include <QFile>
#include <QIcon>
#include <QNetworkProxy>
#include <QPalette>
#include <QStyleFactory>

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    app.setApplicationName(QStringLiteral("NativeCore"));
    app.setApplicationVersion(QStringLiteral("0.2.0"));
    app.setOrganizationName(QStringLiteral("NativeCore"));
    app.setWindowIcon(QIcon(QStringLiteral(":/icons/nativecore.svg")));
    QNetworkProxy::setApplicationProxy(QNetworkProxy::NoProxy);

    QApplication::setStyle(QStyleFactory::create(QStringLiteral("Fusion")));

    QPalette palette;
    palette.setColor(QPalette::Window, QColor(QStringLiteral("#292B30")));
    palette.setColor(QPalette::WindowText, QColor(QStringLiteral("#D5D9DE")));
    palette.setColor(QPalette::Base, QColor(QStringLiteral("#1B1D21")));
    palette.setColor(QPalette::AlternateBase, QColor(QStringLiteral("#1F2125")));
    palette.setColor(QPalette::Text, QColor(QStringLiteral("#D5D9DE")));
    palette.setColor(QPalette::Button, QColor(QStringLiteral("#30333A")));
    palette.setColor(QPalette::ButtonText, QColor(QStringLiteral("#D5D9DE")));
    palette.setColor(QPalette::Highlight, QColor(QStringLiteral("#2E436E")));
    palette.setColor(QPalette::HighlightedText, QColor(QStringLiteral("#FFFFFF")));
    palette.setColor(QPalette::ToolTipBase, QColor(QStringLiteral("#32353B")));
    palette.setColor(QPalette::ToolTipText, QColor(QStringLiteral("#F0F3F5")));
    palette.setColor(QPalette::PlaceholderText, QColor(QStringLiteral("#89939C")));
    app.setPalette(palette);

    QFile themeFile(QStringLiteral(":/theme.qss"));
    if (themeFile.open(QIODevice::ReadOnly | QIODevice::Text)) {
        app.setStyleSheet(QString::fromUtf8(themeFile.readAll()));
    }

    QCommandLineParser parser;
    const QCommandLineOption workspaceOption(
        QStringLiteral("workspace"),
        QStringLiteral("Open workspace directory"),
        QStringLiteral("path"));
    parser.addOption(workspaceOption);
    parser.addPositionalArgument(QStringLiteral("workspace"), QStringLiteral("Workspace directory"));
    parser.parse(app.arguments());

    QString initialWorkspace = parser.value(workspaceOption);
    if (initialWorkspace.isEmpty() && !parser.positionalArguments().isEmpty()) {
        initialWorkspace = parser.positionalArguments().constFirst();
    }

    MainWindow window;
    window.show();
    if (!initialWorkspace.isEmpty()) {
        window.openWorkspacePath(initialWorkspace);
    }
    return app.exec();
}
