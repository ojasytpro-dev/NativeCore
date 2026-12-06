#pragma once

#include <QFileIconProvider>
#include <QFileInfo>
#include <QIcon>
#include <QString>

class FileIconProvider final : public QFileIconProvider {
public:
    FileIconProvider() = default;
    ~FileIconProvider() override = default;

    QIcon icon(IconType type) const override;
    QIcon icon(const QFileInfo &info) const override;

    static QIcon iconForFileName(const QString &fileName);
    static QIcon folderIcon();
};
