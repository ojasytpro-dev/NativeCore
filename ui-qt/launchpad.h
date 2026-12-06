#pragma once

#include <QStringList>
#include <QWidget>

class QButtonGroup;
class QEvent;
class QJsonArray;
class QLabel;
class QLineEdit;
class QListWidget;
class QPushButton;
class QStackedWidget;

/**
 * @brief NativeCore's welcome screen for projects and local development tools.
 */
class WelcomeWidget final : public QWidget {
    Q_OBJECT

public:
    explicit WelcomeWidget(QWidget *parent = nullptr);

    void addRecentProject(const QString &path);
    void removeRecentProject(const QString &path);
    QStringList recentProjects() const;
    void refreshProjects();
    void refreshEnvironment();
    void setOnlineDevices(const QJsonArray &devices);

signals:
    void openProjectRequested(const QString &path);
    void chooseProjectRequested();
    void createExpoRequested();
    void cloneRepositoryRequested();
    void editorFontSizeChanged(int pixels);

protected:
    bool eventFilter(QObject *watched, QEvent *event) override;

private:
    struct EnvCheckRow {
        QLabel *detailLabel = nullptr;
        QLabel *statusPill = nullptr;
    };

    QWidget *buildSidebar();
    QWidget *buildProjectsPage();
    QWidget *buildEnvironmentPage();
    QWidget *buildAppearancePage();

    void applyFilter();
    void updateProjectsEmptyState();
    void saveRecentProjects(const QStringList &paths) const;

    QButtonGroup *m_navGroup = nullptr;
    QPushButton *m_projectsNavBtn = nullptr;
    QPushButton *m_environmentNavBtn = nullptr;
    QPushButton *m_appearanceNavBtn = nullptr;

    QStackedWidget *m_stack = nullptr;

    // Projects page
    QLineEdit *m_searchEdit = nullptr;
    QPushButton *m_openFolderBtn = nullptr;
    QPushButton *m_openBtn = nullptr;
    QPushButton *m_cloneBtn = nullptr;
    QStackedWidget *m_projectsViewStack = nullptr;
    QListWidget *m_projectsList = nullptr;
    QWidget *m_emptyState = nullptr;
    QLabel *m_emptyMessageLabel = nullptr;
    QPushButton *m_emptyOpenBtn = nullptr;

    // Environment page
    EnvCheckRow m_gitCheck;
    EnvCheckRow m_nodeCheck;
    EnvCheckRow m_npxCheck;
    EnvCheckRow m_adbCheck;
    EnvCheckRow m_androidHomeCheck;
    EnvCheckRow m_avdCheck;
    EnvCheckRow m_devicesCheck;
};
