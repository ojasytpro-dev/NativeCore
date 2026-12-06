#include "file_icons.h"

#include <QFile>
#include <QHash>

namespace {

QString resourcePathForExtension(const QString &ext) {
    static const QHash<QString, QString> extensionMap = {
        {QStringLiteral("tsx"), QStringLiteral(":/icons/file-tsx.svg")},
        {QStringLiteral("jsx"), QStringLiteral(":/icons/file-tsx.svg")},
        {QStringLiteral("ts"), QStringLiteral(":/icons/file-ts.svg")},
        {QStringLiteral("mts"), QStringLiteral(":/icons/file-ts.svg")},
        {QStringLiteral("cts"), QStringLiteral(":/icons/file-ts.svg")},
        {QStringLiteral("js"), QStringLiteral(":/icons/file-js.svg")},
        {QStringLiteral("mjs"), QStringLiteral(":/icons/file-js.svg")},
        {QStringLiteral("cjs"), QStringLiteral(":/icons/file-js.svg")},
        {QStringLiteral("json"), QStringLiteral(":/icons/file-json.svg")},
        {QStringLiteral("css"), QStringLiteral(":/icons/file-css.svg")},
        {QStringLiteral("scss"), QStringLiteral(":/icons/file-css.svg")},
        {QStringLiteral("md"), QStringLiteral(":/icons/file-md.svg")},
        {QStringLiteral("mdx"), QStringLiteral(":/icons/file-md.svg")},
        {QStringLiteral("png"), QStringLiteral(":/icons/file-image.svg")},
        {QStringLiteral("jpg"), QStringLiteral(":/icons/file-image.svg")},
        {QStringLiteral("jpeg"), QStringLiteral(":/icons/file-image.svg")},
        {QStringLiteral("svg"), QStringLiteral(":/icons/file-image.svg")},
        {QStringLiteral("webp"), QStringLiteral(":/icons/file-image.svg")},
        {QStringLiteral("gif"), QStringLiteral(":/icons/file-image.svg")},
    };
    return extensionMap.value(ext, QStringLiteral(":/icons/file-generic.svg"));
}

} // namespace

QIcon FileIconProvider::icon(IconType type) const {
    if (type == QAbstractFileIconProvider::Folder) {
        return folderIcon();
    }
    if (type == QAbstractFileIconProvider::File) {
        return QIcon(QStringLiteral(":/icons/file-generic.svg"));
    }
    return QFileIconProvider::icon(type);
}

QIcon FileIconProvider::icon(const QFileInfo &info) const {
    if (info.isDir()) {
        return folderIcon();
    }
    return iconForFileName(info.fileName());
}

QIcon FileIconProvider::iconForFileName(const QString &fileName) {
    const QString ext = QFileInfo(fileName).suffix().toLower();
    return QIcon(resourcePathForExtension(ext));
}

QIcon FileIconProvider::folderIcon() {
    QIcon icon(QStringLiteral(":/icons/folder.svg"));
    if (QFile::exists(QStringLiteral(":/icons/folder-open.svg"))) {
        icon.addFile(QStringLiteral(":/icons/folder-open.svg"), {}, QIcon::Normal, QIcon::On);
        icon.addFile(QStringLiteral(":/icons/folder-open.svg"), {}, QIcon::Selected, QIcon::On);
    }
    return icon;
}
