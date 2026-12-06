#include "launchpad.h"

#include <QAbstractItemView>
#include <QButtonGroup>
#include <QDir>
#include <QEvent>
#include <QFile>
#include <QFileInfo>
#include <QFrame>
#include <QHBoxLayout>
#include <QHashFunctions>
#include <QIcon>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QKeyEvent>
#include <QLabel>
#include <QLineEdit>
#include <QListWidget>
#include <QListWidgetItem>
#include <QProcess>
#include <QPixmap>
#include <QPushButton>
#include <QRegularExpression>
#include <QSettings>
#include <QStackedWidget>
#include <QStandardPaths>
#include <QStyle>
#include <QSpinBox>
#include <QToolButton>
#include <QVBoxLayout>

#include <array>

namespace {
constexpr int kMaxRecentProjects = 20;
constexpr int kProjectRowHeight = 56;

QString normalizeProjectPath(const QString &path) {
    const QString trimmed = path.trimmed();
    if (trimmed.isEmpty()) {
        return {};
    }
    const QFileInfo info(trimmed);
    const QString cleaned = QDir::cleanPath(info.isAbsolute() ? trimmed : info.absoluteFilePath());
    return QDir::fromNativeSeparators(cleaned);
}

QString formatDisplayPath(const QString &path) {
    const QString normalized = QDir::fromNativeSeparators(QDir::cleanPath(path));
    const QString home = QDir::fromNativeSeparators(QDir::cleanPath(QDir::homePath()));
    if (!home.isEmpty()) {
#ifdef Q_OS_WIN
        constexpr Qt::CaseSensitivity cs = Qt::CaseInsensitive;
#else
        constexpr Qt::CaseSensitivity cs = Qt::CaseSensitive;
#endif
        if (normalized.compare(home, cs) == 0) {
            return QStringLiteral("~");
        }
        if (normalized.startsWith(home + QLatin1Char('/'), cs)) {
            return QStringLiteral("~") + normalized.mid(home.size());
        }
    }
    return normalized;
}

QString projectDisplayName(const QString &path) {
    const QString dirName = QDir(path).dirName();
    return dirName.isEmpty() ? path : dirName;
}

QString monogramForName(const QString &name) {
    QStringList tokens;
    QString current;
    for (int i = 0; i < name.size(); ++i) {
        const QChar ch = name.at(i);
        if (!ch.isLetterOrNumber()) {
            if (!current.isEmpty()) {
                tokens.append(current);
                current.clear();
            }
            continue;
        }
        if (!current.isEmpty() && ch.isUpper() && current.back().isLower()) {
            tokens.append(current);
            current.clear();
        }
        current.append(ch);
    }
    if (!current.isEmpty()) {
        tokens.append(current);
    }

    if (tokens.size() >= 2) {
        return QString(tokens.at(0).at(0).toUpper()) + tokens.at(1).at(0).toUpper();
    }
    if (tokens.size() == 1) {
        const QString &tok = tokens.first();
        if (tok.size() >= 2) {
            return tok.left(2).toUpper();
        }
        return tok.toUpper();
    }
    return QStringLiteral("NC");
}

QString accentColorForName(const QString &name) {
    static constexpr std::array<const char *, 8> kPalette = {
        "#356879", "#407482", "#426D78", "#386A72",
        "#486F80", "#3E7682", "#456A76", "#3D707A",
    };
    const std::size_t idx = static_cast<std::size_t>(qHash(name)) % kPalette.size();
    return QString::fromLatin1(kPalette[idx]);
}

QString readGitBranch(const QString &projectPath) {
    const QDir root(projectPath);
    QString gitEntry = root.filePath(QStringLiteral(".git"));
    QFileInfo gitInfo(gitEntry);
    if (!gitInfo.exists()) {
        return {};
    }

    QString headPath;
    if (gitInfo.isDir()) {
        headPath = QDir(gitEntry).filePath(QStringLiteral("HEAD"));
    } else if (gitInfo.isFile()) {
        QFile dotGitFile(gitEntry);
        if (dotGitFile.open(QIODevice::ReadOnly | QIODevice::Text)) {
            const QString line = QString::fromUtf8(dotGitFile.readLine()).trimmed();
            static const QString prefix = QStringLiteral("gitdir:");
            if (line.startsWith(prefix, Qt::CaseInsensitive)) {
                QString target = line.mid(prefix.size()).trimmed();
                if (!QFileInfo(target).isAbsolute()) {
                    target = root.filePath(target);
                }
                headPath = QDir(target).filePath(QStringLiteral("HEAD"));
            }
        }
    }

    if (headPath.isEmpty()) {
        return {};
    }

    QFile headFile(headPath);
    if (!headFile.open(QIODevice::ReadOnly | QIODevice::Text)) {
        return {};
    }

    const QString head = QString::fromUtf8(headFile.readLine()).trimmed();
    static const QString refsHeads = QStringLiteral("ref: refs/heads/");
    static const QString refPrefix = QStringLiteral("ref: ");
    if (head.startsWith(refsHeads)) {
        return head.mid(refsHeads.size());
    }
    if (head.startsWith(refPrefix)) {
        return head.mid(refPrefix.size());
    }
    if (head.size() >= 7) {
        return head.left(7);
    }
    return {};
}

struct FrameworkTag {
    QString label;
    bool isExpo = false;
};

FrameworkTag detectFrameworkTag(const QString &projectPath) {
    QFile pkgFile(QDir(projectPath).filePath(QStringLiteral("package.json")));
    if (!pkgFile.open(QIODevice::ReadOnly | QIODevice::Text)) {
        return {};
    }
    const QJsonDocument doc = QJsonDocument::fromJson(pkgFile.readAll());
    if (!doc.isObject()) {
        return {};
    }
    const QJsonObject root = doc.object();
    const QJsonObject deps = root.value(QStringLiteral("dependencies")).toObject();
    const QJsonObject devDeps = root.value(QStringLiteral("devDependencies")).toObject();

    auto findDep = [&](const QString &key) -> QString {
        if (deps.contains(key)) return deps.value(key).toString();
        if (devDeps.contains(key)) return devDeps.value(key).toString();
        return {};
    };

    const bool hasExpo = deps.contains(QStringLiteral("expo")) || devDeps.contains(QStringLiteral("expo"));
    if (hasExpo) {
        const QString expoVer = findDep(QStringLiteral("expo"));
        static const QRegularExpression majorRx(QStringLiteral("(\\d+)"));
        const QRegularExpressionMatch match = majorRx.match(expoVer);
        if (match.hasMatch()) {
            return {QStringLiteral("Expo SDK %1").arg(match.captured(1)), true};
        }
        return {QStringLiteral("Expo"), true};
    }

    const bool hasRn = deps.contains(QStringLiteral("react-native")) || devDeps.contains(QStringLiteral("react-native"));
    if (hasRn) {
        return {QStringLiteral("React Native"), false};
    }

    return {};
}

QFrame *makeDivider(QWidget *parent) {
    auto *line = new QFrame(parent);
    line->setFixedHeight(1);
    line->setFrameShape(QFrame::NoFrame);
    line->setStyleSheet(QStringLiteral("background-color: #34373D; border: none;"));
    return line;
}

class ProjectRowWidget final : public QWidget {
public:
    ProjectRowWidget(const QString &path, QWidget *parent = nullptr)
        : QWidget(parent),
          m_path(path) {
        setAttribute(Qt::WA_TranslucentBackground, true);
        setMinimumHeight(kProjectRowHeight);
        setMouseTracking(true);

        const QString name = projectDisplayName(path);
        const QString initials = monogramForName(name);
        const QString badgeColor = accentColorForName(name);
        const QString branch = readGitBranch(path);
        const FrameworkTag framework = detectFrameworkTag(path);
        const bool exists = QFileInfo::exists(path);

        auto *rowLayout = new QHBoxLayout(this);
        rowLayout->setContentsMargins(10, 8, 10, 8);
        rowLayout->setSpacing(12);

        // Left: 36x36 rounded-square monogram badge
        auto *badge = new QLabel(initials, this);
        badge->setFixedSize(36, 36);
        badge->setAlignment(Qt::AlignCenter);
        badge->setStyleSheet(QStringLiteral(
            "background-color: %1; color: #F2FBFD; border-radius: 6px;"
            "font-size: 13px; font-weight: 700;")
            .arg(badgeColor));
        rowLayout->addWidget(badge, 0, Qt::AlignVCenter);

        // Center: Project name + inline Git/Expo metadata + muted path
        auto *centerLayout = new QVBoxLayout();
        centerLayout->setContentsMargins(0, 0, 0, 0);
        centerLayout->setSpacing(3);

        auto *topLine = new QHBoxLayout();
        topLine->setContentsMargins(0, 0, 0, 0);
        topLine->setSpacing(8);

        auto *nameLabel = new QLabel(name, this);
        nameLabel->setStyleSheet(QStringLiteral(
            "background: transparent; color: %1; font-size: 13px; font-weight: 600;")
            .arg(exists ? QStringLiteral("#E9EDF0") : QStringLiteral("#9AA3AC")));
        topLine->addWidget(nameLabel);

        if (!branch.isEmpty()) {
            auto *branchWrap = new QWidget(this);
            branchWrap->setAttribute(Qt::WA_TranslucentBackground, true);
            auto *branchLayout = new QHBoxLayout(branchWrap);
            branchLayout->setContentsMargins(0, 0, 0, 0);
            branchLayout->setSpacing(4);

            auto *branchIcon = new QLabel(branchWrap);
            branchIcon->setPixmap(QIcon(QStringLiteral(":/icons/git-branch.svg")).pixmap(12, 12));
            branchIcon->setFixedSize(12, 12);
            branchIcon->setStyleSheet(QStringLiteral("background: transparent;"));
            branchLayout->addWidget(branchIcon, 0, Qt::AlignVCenter);

            auto *branchLabel = new QLabel(branch, branchWrap);
            branchLabel->setStyleSheet(QStringLiteral(
                "background: transparent; color: #AAB2BA; font-size: 11px; font-weight: 500;"));
            branchLayout->addWidget(branchLabel, 0, Qt::AlignVCenter);

            topLine->addWidget(branchWrap, 0, Qt::AlignVCenter);
        }

        if (!framework.label.isEmpty()) {
            auto *tagLabel = new QLabel(framework.label, this);
            if (framework.isExpo) {
                tagLabel->setStyleSheet(QStringLiteral(
                    "background-color: #293E45; color: #91CFDE; border: 1px solid #3C6570;"
                    "border-radius: 4px; padding: 1px 7px; font-size: 10px; font-weight: 600;"));
            } else {
                tagLabel->setStyleSheet(QStringLiteral(
                    "background-color: #293E45; color: #91CFDE; border: 1px solid #3C6570;"
                    "border-radius: 4px; padding: 1px 7px; font-size: 10px; font-weight: 600;"));
            }
            topLine->addWidget(tagLabel, 0, Qt::AlignVCenter);
        }

        if (!exists) {
            auto *missingLabel = new QLabel(tr("Missing"), this);
            missingLabel->setStyleSheet(QStringLiteral(
                "background-color: #451A03; color: #FBBF24; border: 1px solid #78350F;"
                "border-radius: 9px; padding: 1px 7px; font-size: 10px; font-weight: 600;"));
            topLine->addWidget(missingLabel, 0, Qt::AlignVCenter);
        }

        topLine->addStretch(1);
        centerLayout->addLayout(topLine);

        auto *pathLabel = new QLabel(formatDisplayPath(path), this);
        pathLabel->setStyleSheet(QStringLiteral(
            "background: transparent; color: #9AA3AC; font-size: 11px;"));
        centerLayout->addWidget(pathLabel);

        rowLayout->addLayout(centerLayout, 1);

        m_openButton = new QToolButton(this);
        m_openButton->setText(tr("Open"));
        m_openButton->setObjectName(QStringLiteral("recentOpenButton"));
        m_openButton->setToolTip(tr("Open workspace"));
        m_openButton->setCursor(Qt::PointingHandCursor);
        m_openButton->setFixedWidth(48);
        m_openButton->setFocusPolicy(Qt::NoFocus);
        m_openButton->setEnabled(false);
        rowLayout->addWidget(m_openButton, 0, Qt::AlignVCenter);

        // Right: subtle hover/action "×" remove button
        m_removeButton = new QToolButton(this);
        m_removeButton->setText(QString::fromUtf8("\u00D7"));
        m_removeButton->setToolTip(tr("Remove from recent projects"));
        m_removeButton->setFixedSize(24, 24);
        m_removeButton->setCursor(Qt::PointingHandCursor);
        m_removeButton->setFocusPolicy(Qt::NoFocus);
        updateRemoveButtonStyle(false);
        rowLayout->addWidget(m_removeButton, 0, Qt::AlignVCenter);
    }

    QToolButton *removeButton() const { return m_removeButton; }
    QToolButton *openButton() const { return m_openButton; }
    const QString &projectPath() const { return m_path; }

protected:
    void enterEvent(QEnterEvent *event) override {
        m_openButton->setEnabled(true);
        m_openButton->setProperty("rowHovered", true);
        m_openButton->style()->unpolish(m_openButton);
        m_openButton->style()->polish(m_openButton);
        updateRemoveButtonStyle(true);
        QWidget::enterEvent(event);
    }

    void leaveEvent(QEvent *event) override {
        m_openButton->setEnabled(false);
        m_openButton->setProperty("rowHovered", false);
        m_openButton->style()->unpolish(m_openButton);
        m_openButton->style()->polish(m_openButton);
        updateRemoveButtonStyle(false);
        QWidget::leaveEvent(event);
    }

private:
    void updateRemoveButtonStyle(bool rowHovered) {
        const QString restColor = rowHovered ? QStringLiteral("#B7C0C7") : QStringLiteral("transparent");
        m_removeButton->setStyleSheet(QStringLiteral(
            "QToolButton { background: transparent; border: none; border-radius: 5px;"
            "  color: %1; font-size: 15px; font-weight: 600; padding: 0px; }"
            "QToolButton:hover { background-color: #3A3E45; color: #E8B2B2; }")
            .arg(restColor));
    }

    QString m_path;
    QToolButton *m_removeButton = nullptr;
    QToolButton *m_openButton = nullptr;
};
} // namespace

WelcomeWidget::WelcomeWidget(QWidget *parent)
    : QWidget(parent) {
    setObjectName(QStringLiteral("launchpad"));
    setAttribute(Qt::WA_StyledBackground, true);
    setMinimumSize(760, 500);

    auto *rootLayout = new QHBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->setSpacing(0);

    rootLayout->addWidget(buildSidebar());

    auto *mainFrame = new QFrame(this);
    mainFrame->setObjectName(QStringLiteral("launchpadMain"));
    mainFrame->setAttribute(Qt::WA_StyledBackground, true);
    mainFrame->setFrameShape(QFrame::NoFrame);

    auto *mainLayout = new QVBoxLayout(mainFrame);
    mainLayout->setContentsMargins(0, 0, 0, 0);
    mainLayout->setSpacing(0);

    m_stack = new QStackedWidget(mainFrame);
    m_stack->addWidget(buildProjectsPage());
    m_stack->addWidget(buildEnvironmentPage());
    m_stack->addWidget(buildAppearancePage());
    m_stack->setMaximumWidth(1080);
    mainLayout->addWidget(m_stack, 1, Qt::AlignHCenter);

    rootLayout->addWidget(mainFrame, 1);

    connect(m_navGroup, &QButtonGroup::idClicked, this, [this](int id) {
        m_stack->setCurrentIndex(id);
        if (id == 1) {
            refreshEnvironment();
        }
    });

    refreshProjects();
    refreshEnvironment();
    setOnlineDevices(QJsonArray());
}

QWidget *WelcomeWidget::buildSidebar() {
    auto *sidebar = new QFrame(this);
    sidebar->setObjectName(QStringLiteral("launchpadSidebar"));
    sidebar->setAttribute(Qt::WA_StyledBackground, true);
    sidebar->setFrameShape(QFrame::NoFrame);
    sidebar->setFixedWidth(180);

    auto *layout = new QVBoxLayout(sidebar);
    layout->setContentsMargins(10, 20, 10, 14);
    layout->setSpacing(6);

    // Top brand header
    auto *header = new QWidget(sidebar);
    header->setAttribute(Qt::WA_TranslucentBackground, true);
    auto *headerLayout = new QHBoxLayout(header);
    headerLayout->setContentsMargins(6, 0, 6, 0);
    headerLayout->setSpacing(10);

    auto *logoLabel = new QLabel(header);
    logoLabel->setFixedSize(28, 28);
    logoLabel->setPixmap(QIcon(QStringLiteral(":/icons/nativecore.svg")).pixmap(28, 28));
    logoLabel->setStyleSheet(QStringLiteral("background: transparent;"));
    headerLayout->addWidget(logoLabel, 0, Qt::AlignVCenter);

    auto *brandTextLayout = new QVBoxLayout();
    brandTextLayout->setContentsMargins(0, 0, 0, 0);
    brandTextLayout->setSpacing(1);

    auto *titleLabel = new QLabel(QStringLiteral("NativeCore"), header);
    titleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #E9EDF0; font-size: 14px; font-weight: 700;"));
    brandTextLayout->addWidget(titleLabel);

    auto *subtitleLabel = new QLabel(QStringLiteral("v0.2.0 \u2022 React Native"), header);
    subtitleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #9AA3AC; font-size: 11px;"));
    brandTextLayout->addWidget(subtitleLabel);

    headerLayout->addLayout(brandTextLayout, 1);
    layout->addWidget(header);
    layout->addSpacing(18);

    // Vertical navigation list
    m_navGroup = new QButtonGroup(this);
    m_navGroup->setExclusive(true);

    auto makeNavButton = [&](const QString &label, const QString &iconPath, int pageId) {
        auto *btn = new QPushButton(QIcon(iconPath), label, sidebar);
        btn->setObjectName(QStringLiteral("launchpadNavButton"));
        btn->setCheckable(true);
        btn->setIconSize(QSize(16, 16));
        btn->setCursor(Qt::PointingHandCursor);
        btn->setFocusPolicy(Qt::NoFocus);
        m_navGroup->addButton(btn, pageId);
        layout->addWidget(btn);
        return btn;
    };

    m_projectsNavBtn = makeNavButton(tr("Projects"), QStringLiteral(":/icons/folder.svg"), 0);
    auto *newExpoNav = new QPushButton(QIcon(QStringLiteral(":/icons/workspace-new.svg")), tr("New Expo App"), sidebar);
    newExpoNav->setObjectName(QStringLiteral("launchpadNavButton"));
    newExpoNav->setIconSize(QSize(16, 16));
    newExpoNav->setCursor(Qt::PointingHandCursor);
    connect(newExpoNav, &QPushButton::clicked, this, &WelcomeWidget::createExpoRequested);
    layout->addWidget(newExpoNav);
    m_environmentNavBtn = makeNavButton(tr("SDK & Environment"), QStringLiteral(":/icons/stethoscope.svg"), 1);
    m_appearanceNavBtn = makeNavButton(tr("Settings"), QStringLiteral(":/icons/moon.svg"), 2);
    m_projectsNavBtn->setChecked(true);

    layout->addStretch(1);
    layout->addWidget(makeDivider(sidebar));
    layout->addSpacing(4);

    // Bottom Settings/Info footer
    auto *footer = new QWidget(sidebar);
    footer->setAttribute(Qt::WA_TranslucentBackground, true);
    auto *footerLayout = new QHBoxLayout(footer);
    footerLayout->setContentsMargins(4, 2, 4, 0);
    footerLayout->setSpacing(6);

    auto *envQuickBtn = new QPushButton(QIcon(QStringLiteral(":/icons/stethoscope.svg")), tr("Diagnostics"), footer);
    envQuickBtn->setObjectName(QStringLiteral("iconButton"));
    envQuickBtn->setIconSize(QSize(14, 14));
    envQuickBtn->setCursor(Qt::PointingHandCursor);
    envQuickBtn->setFocusPolicy(Qt::NoFocus);
    envQuickBtn->setToolTip(tr("Open Environment diagnostics"));
    envQuickBtn->setStyleSheet(QStringLiteral(
        "QPushButton { background: transparent; border: none; border-radius: 5px;"
        "  color: #9AA3AC; font-size: 11px; padding: 4px 6px; }"
        "QPushButton:hover { background-color: #34383E; color: #E9EDF0; }"));
    connect(envQuickBtn, &QPushButton::clicked, this, [this] {
        m_environmentNavBtn->setChecked(true);
        m_stack->setCurrentIndex(1);
        refreshEnvironment();
    });
    footerLayout->addWidget(envQuickBtn);

    footerLayout->addStretch(1);

    auto *versionLabel = new QLabel(QStringLiteral("Qt 6.8"), footer);
    versionLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #89939C; font-size: 11px;"));
    footerLayout->addWidget(versionLabel);

    layout->addWidget(footer);
    return sidebar;
}

QWidget *WelcomeWidget::buildProjectsPage() {
    auto *page = new QWidget(this);
    page->setAttribute(Qt::WA_TranslucentBackground, true);

    auto *layout = new QVBoxLayout(page);
    layout->setContentsMargins(28, 24, 28, 24);
    layout->setSpacing(16);

    // Top toolbar
    auto *toolbar = new QHBoxLayout();
    toolbar->setContentsMargins(0, 0, 0, 0);
    toolbar->setSpacing(8);

    m_searchEdit = new QLineEdit(page);
    m_searchEdit->setObjectName(QStringLiteral("launchpadSearch"));
    m_searchEdit->setPlaceholderText(tr("Search projects..."));
    m_searchEdit->setClearButtonEnabled(true);
    m_searchEdit->setMinimumHeight(34);
    m_searchEdit->addAction(QIcon(QStringLiteral(":/icons/search.svg")), QLineEdit::LeadingPosition);
    connect(m_searchEdit, &QLineEdit::textChanged, this, &WelcomeWidget::applyFilter);
    toolbar->addWidget(m_searchEdit, 1);

    m_openFolderBtn = new QPushButton(QIcon(QStringLiteral(":/icons/folder-open.svg")), tr("Open Folder"), page);
    m_openFolderBtn->setObjectName(QStringLiteral("secondaryButton"));
    m_openFolderBtn->setMinimumHeight(34);
    m_openFolderBtn->setCursor(Qt::PointingHandCursor);
    m_openFolderBtn->setToolTip(tr("Browse for a React Native or Expo folder"));
    connect(m_openFolderBtn, &QPushButton::clicked, this, &WelcomeWidget::chooseProjectRequested);
    toolbar->addWidget(m_openFolderBtn);

    m_openBtn = new QPushButton(QIcon(QStringLiteral(":/icons/workspace-new.svg")), tr("New Expo Project"), page);
    m_openBtn->setObjectName(QStringLiteral("primaryButton"));
    m_openBtn->setMinimumHeight(34);
    m_openBtn->setCursor(Qt::PointingHandCursor);
    m_openBtn->setToolTip(tr("Scaffold an Expo project"));
    connect(m_openBtn, &QPushButton::clicked, this, &WelcomeWidget::createExpoRequested);
    toolbar->insertWidget(1, m_openBtn);

    m_cloneBtn = new QPushButton(QIcon(QStringLiteral(":/icons/clone.svg")), tr("Clone Repository"), page);
    m_cloneBtn->setObjectName(QStringLiteral("secondaryButton"));
    m_cloneBtn->setMinimumHeight(34);
    m_cloneBtn->setCursor(Qt::PointingHandCursor);
    connect(m_cloneBtn, &QPushButton::clicked, this, &WelcomeWidget::cloneRepositoryRequested);
    toolbar->addWidget(m_cloneBtn);

    layout->addLayout(toolbar);

    // Recent projects list / empty state stack
    m_projectsViewStack = new QStackedWidget(page);

    m_projectsList = new QListWidget(m_projectsViewStack);
    m_projectsList->setObjectName(QStringLiteral("recentProjectsList"));
    m_projectsList->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    m_projectsList->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    m_projectsList->setSelectionMode(QAbstractItemView::SingleSelection);
    m_projectsList->setUniformItemSizes(true);
    m_projectsList->setSpacing(0);
    m_projectsList->installEventFilter(this);

    connect(m_projectsList, &QListWidget::itemClicked, this, [this](QListWidgetItem *item) {
        if (!item) return;
        const QString path = item->data(Qt::UserRole).toString();
        if (!path.isEmpty()) {
            emit openProjectRequested(path);
        }
    });

    m_emptyState = new QWidget(m_projectsViewStack);
    m_emptyState->setAttribute(Qt::WA_TranslucentBackground, true);
    auto *emptyLayout = new QVBoxLayout(m_emptyState);
    emptyLayout->setContentsMargins(32, 32, 32, 32);
    emptyLayout->setSpacing(12);
    emptyLayout->addStretch(1);

    auto *emptyIcon = new QLabel(m_emptyState);
    emptyIcon->setPixmap(QIcon(QStringLiteral(":/icons/folder-open.svg")).pixmap(40, 40));
    emptyIcon->setAlignment(Qt::AlignCenter);
    emptyIcon->setStyleSheet(QStringLiteral("background: transparent;"));
    emptyLayout->addWidget(emptyIcon);

    m_emptyMessageLabel = new QLabel(
        tr("No recent React Native or Expo projects \u2014 click Open to browse"), m_emptyState);
    m_emptyMessageLabel->setAlignment(Qt::AlignCenter);
    m_emptyMessageLabel->setWordWrap(true);
    m_emptyMessageLabel->setMinimumWidth(340);
    m_emptyMessageLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #9AA3AC; font-size: 13px;"));
    emptyLayout->addWidget(m_emptyMessageLabel);

    m_emptyOpenBtn = new QPushButton(tr("Open Project"), m_emptyState);
    m_emptyOpenBtn->setObjectName(QStringLiteral("primaryButton"));
    m_emptyOpenBtn->setMinimumHeight(34);
    m_emptyOpenBtn->setCursor(Qt::PointingHandCursor);
    connect(m_emptyOpenBtn, &QPushButton::clicked, this, &WelcomeWidget::chooseProjectRequested);
    emptyLayout->addWidget(m_emptyOpenBtn, 0, Qt::AlignHCenter);

    emptyLayout->addStretch(1);

    m_projectsViewStack->addWidget(m_projectsList);
    m_projectsViewStack->addWidget(m_emptyState);
    layout->addWidget(m_projectsViewStack, 1);

    return page;
}

QWidget *WelcomeWidget::buildEnvironmentPage() {
    auto *page = new QWidget(this);
    page->setAttribute(Qt::WA_TranslucentBackground, true);

    auto *layout = new QVBoxLayout(page);
    layout->setContentsMargins(28, 24, 28, 24);
    layout->setSpacing(16);

    // Header
    auto *headerLayout = new QHBoxLayout();
    headerLayout->setContentsMargins(0, 0, 0, 0);
    headerLayout->setSpacing(12);

    auto *titleBox = new QVBoxLayout();
    titleBox->setContentsMargins(0, 0, 0, 0);
    titleBox->setSpacing(3);

    auto *titleLabel = new QLabel(tr("Environment"), page);
    titleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #E9EDF0; font-size: 18px; font-weight: 700;"));
    titleBox->addWidget(titleLabel);

    auto *subtitleLabel = new QLabel(
        tr("Local React Native & Android toolchain diagnostics"), page);
    subtitleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #9AA3AC; font-size: 12px;"));
    titleBox->addWidget(subtitleLabel);

    headerLayout->addLayout(titleBox, 1);

    auto *rescanBtn = new QPushButton(QIcon(QStringLiteral(":/icons/refresh.svg")), tr("Re-scan"), page);
    rescanBtn->setObjectName(QStringLiteral("secondaryButton"));
    rescanBtn->setMinimumHeight(32);
    rescanBtn->setCursor(Qt::PointingHandCursor);
    connect(rescanBtn, &QPushButton::clicked, this, &WelcomeWidget::refreshEnvironment);
    headerLayout->addWidget(rescanBtn, 0, Qt::AlignVCenter);

    layout->addLayout(headerLayout);

    // Environment diagnostics card
    auto *card = new QFrame(page);
    card->setObjectName(QStringLiteral("islandCard"));
    card->setAttribute(Qt::WA_StyledBackground, true);
    card->setFrameShape(QFrame::NoFrame);

    auto *cardLayout = new QVBoxLayout(card);
    cardLayout->setContentsMargins(0, 0, 0, 0);
    cardLayout->setSpacing(0);

    auto addEnvRow = [&](const QString &name, const QString &subtitle, EnvCheckRow &outRow, bool withDivider) {
        auto *row = new QWidget(card);
        row->setAttribute(Qt::WA_TranslucentBackground, true);
        auto *rowLayout = new QHBoxLayout(row);
        rowLayout->setContentsMargins(16, 14, 16, 14);
        rowLayout->setSpacing(12);

        auto *left = new QVBoxLayout();
        left->setContentsMargins(0, 0, 0, 0);
        left->setSpacing(2);

        auto *nameLbl = new QLabel(name, row);
        nameLbl->setStyleSheet(QStringLiteral(
            "background: transparent; color: #E9EDF0; font-size: 13px; font-weight: 600;"));
        left->addWidget(nameLbl);

        auto *subLbl = new QLabel(subtitle, row);
        subLbl->setStyleSheet(QStringLiteral(
            "background: transparent; color: #89939C; font-size: 11px;"));
        left->addWidget(subLbl);

        outRow.detailLabel = new QLabel(row);
        outRow.detailLabel->setTextInteractionFlags(Qt::TextSelectableByMouse);
        outRow.detailLabel->setStyleSheet(QStringLiteral(
            "background: transparent; color: #AAB2BA; font-family: \"JetBrains Mono\", \"Cascadia Code\", \"Consolas\", monospace; font-size: 11px;"));
        left->addWidget(outRow.detailLabel);

        rowLayout->addLayout(left, 1);

        outRow.statusPill = new QLabel(row);
        outRow.statusPill->setAlignment(Qt::AlignCenter);
        outRow.statusPill->setMinimumWidth(72);
        rowLayout->addWidget(outRow.statusPill, 0, Qt::AlignVCenter);

        cardLayout->addWidget(row);
        if (withDivider) {
            cardLayout->addWidget(makeDivider(card));
        }
    };

    addEnvRow(QStringLiteral("git"), tr("Source control & branch detection"), m_gitCheck, true);
    addEnvRow(QStringLiteral("node"), tr("JavaScript runtime for Metro bundler"), m_nodeCheck, true);
    addEnvRow(QStringLiteral("Expo CLI"), tr("Expo project runner through npx"), m_npxCheck, true);
    addEnvRow(QStringLiteral("adb"), tr("Android Debug Bridge for device streaming & APK install"), m_adbCheck, true);
    addEnvRow(QStringLiteral("ANDROID_HOME / ANDROID_SDK_ROOT"), tr("Android SDK root directory"), m_androidHomeCheck, true);
    addEnvRow(tr("Android AVDs"), tr("Installed virtual devices"), m_avdCheck, true);
    addEnvRow(tr("Connected devices"), tr("Online devices reported by NativeCore engine"), m_devicesCheck, false);

    layout->addWidget(card);
    layout->addStretch(1);
    return page;
}

QWidget *WelcomeWidget::buildAppearancePage() {
    auto *page = new QWidget(this);
    page->setAttribute(Qt::WA_TranslucentBackground, true);

    auto *layout = new QVBoxLayout(page);
    layout->setContentsMargins(28, 24, 28, 24);
    layout->setSpacing(16);

    auto *titleBox = new QVBoxLayout();
    titleBox->setContentsMargins(0, 0, 0, 0);
    titleBox->setSpacing(3);

    auto *titleLabel = new QLabel(tr("Settings"), page);
    titleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #E9EDF0; font-size: 18px; font-weight: 700;"));
    titleBox->addWidget(titleLabel);

    auto *subtitleLabel = new QLabel(
        tr("Active workspace theme, typography, and video pipeline configuration"), page);
    subtitleLabel->setStyleSheet(QStringLiteral(
        "background: transparent; color: #9AA3AC; font-size: 12px;"));
    titleBox->addWidget(subtitleLabel);

    layout->addLayout(titleBox);

    auto *fontRow = new QFrame(page);
    fontRow->setObjectName(QStringLiteral("settingsRow"));
    auto *fontLayout = new QHBoxLayout(fontRow);
    fontLayout->setContentsMargins(14, 10, 14, 10);
    fontLayout->addWidget(new QLabel(tr("Editor font size"), fontRow));
    fontLayout->addStretch(1);
    auto *fontSize = new QSpinBox(fontRow);
    fontSize->setRange(11, 20);
    fontSize->setSuffix(tr(" px"));
    QSettings settings(QStringLiteral("NativeCore"), QStringLiteral("NativeCore"));
    fontSize->setValue(qBound(11, settings.value(QStringLiteral("editor/fontSize"), 13).toInt(), 20));
    connect(fontSize, QOverload<int>::of(&QSpinBox::valueChanged), this, [this](int pixels) {
        QSettings settings(QStringLiteral("NativeCore"), QStringLiteral("NativeCore"));
        settings.setValue(QStringLiteral("editor/fontSize"), pixels);
        emit editorFontSizeChanged(pixels);
    });
    fontLayout->addWidget(fontSize);
    layout->addWidget(fontRow);

    auto *card = new QFrame(page);
    card->setObjectName(QStringLiteral("islandCard"));
    card->setAttribute(Qt::WA_StyledBackground, true);
    card->setFrameShape(QFrame::NoFrame);

    auto *cardLayout = new QVBoxLayout(card);
    cardLayout->setContentsMargins(0, 0, 0, 0);
    cardLayout->setSpacing(0);

    auto addRow = [&](const QString &key, const QString &value, const QString &description, bool monoValue, bool withDivider) {
        auto *row = new QWidget(card);
        row->setAttribute(Qt::WA_TranslucentBackground, true);
        auto *rowLayout = new QHBoxLayout(row);
        rowLayout->setContentsMargins(16, 14, 16, 14);
        rowLayout->setSpacing(12);

        auto *left = new QVBoxLayout();
        left->setContentsMargins(0, 0, 0, 0);
        left->setSpacing(2);

        auto *keyLbl = new QLabel(key, row);
        keyLbl->setStyleSheet(QStringLiteral(
            "background: transparent; color: #E9EDF0; font-size: 13px; font-weight: 600;"));
        left->addWidget(keyLbl);

        auto *descLbl = new QLabel(description, row);
        descLbl->setStyleSheet(QStringLiteral(
            "background: transparent; color: #9AA3AC; font-size: 11px;"));
        left->addWidget(descLbl);

        rowLayout->addLayout(left, 1);

        auto *valLbl = new QLabel(value, row);
        const QString fontCss = monoValue
            ? QStringLiteral("font-family: \"JetBrains Mono\", \"Cascadia Code\", \"Consolas\", monospace;")
            : QString();
        valLbl->setStyleSheet(QStringLiteral(
            "background-color: #2B2E34; color: #D5D9DE; border: 1px solid #41454C;"
            "border-radius: 6px; padding: 4px 10px; font-size: 12px; font-weight: 500; %1")
            .arg(fontCss));
        rowLayout->addWidget(valLbl, 0, Qt::AlignVCenter);

        cardLayout->addWidget(row);
        if (withDivider) {
            cardLayout->addWidget(makeDivider(card));
        }
    };

    addRow(tr("Active Theme"),
           QStringLiteral("NativeCore Graphite"),
           tr("Graphite frame (#292B30) with focused editor and tool panes"),
           false,
           true);
    addRow(tr("UI Font"),
           QStringLiteral("Inter 12px"),
           tr("Primary workspace chrome, navigation, and inspector labels"),
           false,
           true);
    addRow(tr("Editor Font"),
           QStringLiteral("JetBrains Mono 13px"),
           tr("Code editor, route map, Metro console, and embedded terminal"),
           true,
           true);
    addRow(tr("Video Decoder"),
           QStringLiteral("D3D11VA / Software H.264"),
           tr("Hardware-accelerated Android stream decode with software fallback"),
           false,
           false);

    layout->addWidget(card);
    layout->addStretch(1);
    return page;
}

void WelcomeWidget::addRecentProject(const QString &path) {
    const QString normalized = normalizeProjectPath(path);
    if (normalized.isEmpty()) {
        return;
    }

    QStringList list = recentProjects();
#ifdef Q_OS_WIN
    constexpr Qt::CaseSensitivity cs = Qt::CaseInsensitive;
#else
    constexpr Qt::CaseSensitivity cs = Qt::CaseSensitive;
#endif
    for (int i = list.size() - 1; i >= 0; --i) {
        if (normalizeProjectPath(list.at(i)).compare(normalized, cs) == 0) {
            list.removeAt(i);
        }
    }

    list.prepend(normalized);
    while (list.size() > kMaxRecentProjects) {
        list.removeLast();
    }

    saveRecentProjects(list);
    refreshProjects();
}

void WelcomeWidget::removeRecentProject(const QString &path) {
    const QString normalized = normalizeProjectPath(path);
    if (normalized.isEmpty()) {
        return;
    }

    QStringList list = recentProjects();
#ifdef Q_OS_WIN
    constexpr Qt::CaseSensitivity cs = Qt::CaseInsensitive;
#else
    constexpr Qt::CaseSensitivity cs = Qt::CaseSensitive;
#endif
    bool changed = false;
    for (int i = list.size() - 1; i >= 0; --i) {
        if (normalizeProjectPath(list.at(i)).compare(normalized, cs) == 0) {
            list.removeAt(i);
            changed = true;
        }
    }

    if (changed) {
        saveRecentProjects(list);
        refreshProjects();
    }
}

QStringList WelcomeWidget::recentProjects() const {
    QSettings settings(QStringLiteral("NativeCore"), QStringLiteral("NativeCore"));
    const QStringList raw = settings.value(QStringLiteral("recentProjects")).toStringList();
    QStringList cleaned;
    cleaned.reserve(raw.size());
#ifdef Q_OS_WIN
    constexpr Qt::CaseSensitivity cs = Qt::CaseInsensitive;
#else
    constexpr Qt::CaseSensitivity cs = Qt::CaseSensitive;
#endif
    for (const QString &entry : raw) {
        const QString norm = normalizeProjectPath(entry);
        if (norm.isEmpty()) {
            continue;
        }
        bool duplicate = false;
        for (const QString &existing : cleaned) {
            if (existing.compare(norm, cs) == 0) {
                duplicate = true;
                break;
            }
        }
        if (!duplicate) {
            cleaned.append(norm);
        }
    }
    return cleaned;
}

void WelcomeWidget::saveRecentProjects(const QStringList &paths) const {
    QSettings settings(QStringLiteral("NativeCore"), QStringLiteral("NativeCore"));
    settings.setValue(QStringLiteral("recentProjects"), paths);
}

void WelcomeWidget::refreshProjects() {
    m_projectsList->clear();
    const QStringList paths = recentProjects();

    for (const QString &path : paths) {
        auto *item = new QListWidgetItem(m_projectsList);
        item->setData(Qt::UserRole, path);
        item->setSizeHint(QSize(0, kProjectRowHeight));

        auto *rowWidget = new ProjectRowWidget(path, m_projectsList);
        connect(rowWidget->openButton(), &QToolButton::clicked, this, [this, path] {
            emit openProjectRequested(path);
        });
        connect(rowWidget->removeButton(), &QToolButton::clicked, this, [this, path] {
            removeRecentProject(path);
        });
        m_projectsList->setItemWidget(item, rowWidget);
    }

    applyFilter();
}

void WelcomeWidget::applyFilter() {
    const QString query = m_searchEdit ? m_searchEdit->text().trimmed() : QString();
    for (int i = 0; i < m_projectsList->count(); ++i) {
        QListWidgetItem *item = m_projectsList->item(i);
        const QString path = item->data(Qt::UserRole).toString();
        const QString name = projectDisplayName(path);
        const bool visible = query.isEmpty()
            || name.contains(query, Qt::CaseInsensitive)
            || path.contains(query, Qt::CaseInsensitive);
        item->setHidden(!visible);
    }
    updateProjectsEmptyState();
}

void WelcomeWidget::updateProjectsEmptyState() {
    const int total = m_projectsList->count();
    int visibleCount = 0;
    for (int i = 0; i < total; ++i) {
        if (!m_projectsList->item(i)->isHidden()) {
            ++visibleCount;
        }
    }

    if (total == 0) {
        m_emptyMessageLabel->setText(
            tr("No recent React Native or Expo projects \u2014 click Open to browse"));
        m_emptyOpenBtn->setVisible(true);
        m_projectsViewStack->setCurrentWidget(m_emptyState);
    } else if (visibleCount == 0) {
        m_emptyMessageLabel->setText(
            tr("No projects match \"%1\"").arg(m_searchEdit->text().trimmed()));
        m_emptyOpenBtn->setVisible(false);
        m_projectsViewStack->setCurrentWidget(m_emptyState);
    } else {
        m_projectsViewStack->setCurrentWidget(m_projectsList);
    }
}

void WelcomeWidget::refreshEnvironment() {
    auto applyPill = [](EnvCheckRow &row, bool ready, const QString &detail) {
        row.detailLabel->setText(detail);
        if (ready) {
            row.statusPill->setText(tr("Ready"));
            row.statusPill->setStyleSheet(QStringLiteral(
                "background-color: #064E3B; color: #34D399; border: 1px solid #065F46;"
                "border-radius: 10px; padding: 3px 10px; font-size: 11px; font-weight: 600;"));
        } else {
            row.statusPill->setText(tr("Missing"));
            row.statusPill->setStyleSheet(QStringLiteral(
                "background-color: #451A03; color: #FBBF24; border: 1px solid #78350F;"
                "border-radius: 10px; padding: 3px 10px; font-size: 11px; font-weight: 600;"));
        }
    };

    const QString gitPath = QStandardPaths::findExecutable(QStringLiteral("git"));
    applyPill(m_gitCheck, !gitPath.isEmpty(),
              gitPath.isEmpty() ? tr("Not found in PATH") : QDir::toNativeSeparators(gitPath));

    const QString nodePath = QStandardPaths::findExecutable(QStringLiteral("node"));
    applyPill(m_nodeCheck, !nodePath.isEmpty(),
              nodePath.isEmpty() ? tr("Not found in PATH") : QDir::toNativeSeparators(nodePath));

    const QString npxPath = QStandardPaths::findExecutable(QStringLiteral("npx"));
    const QString expoPath = QStandardPaths::findExecutable(QStringLiteral("expo"));
    applyPill(m_npxCheck, !expoPath.isEmpty(),
              !expoPath.isEmpty() ? QDir::toNativeSeparators(expoPath)
              : npxPath.isEmpty() ? tr("Expo CLI and npx not found")
                                  : tr("Available on demand through npx"));
    if (expoPath.isEmpty() && !npxPath.isEmpty()) {
        m_npxCheck.statusPill->setText(tr("On demand"));
        m_npxCheck.statusPill->setStyleSheet(QStringLiteral(
            "background-color: #283753; color: #A9C7F5; border: 1px solid #3D5480;"
            "border-radius: 5px; padding: 3px 8px; font-size: 11px;"));
    }

    QString androidHome = qEnvironmentVariable("ANDROID_HOME").trimmed();
    QString sdkVarName = QStringLiteral("ANDROID_HOME");
    if (androidHome.isEmpty()) {
        androidHome = qEnvironmentVariable("ANDROID_SDK_ROOT").trimmed();
        sdkVarName = QStringLiteral("ANDROID_SDK_ROOT");
    }

    QString adbPath = QStandardPaths::findExecutable(QStringLiteral("adb"));
    if (adbPath.isEmpty() && !androidHome.isEmpty()) {
        adbPath = QStandardPaths::findExecutable(
            QStringLiteral("adb"),
            {QDir(androidHome).filePath(QStringLiteral("platform-tools"))});
    }
    applyPill(m_adbCheck, !adbPath.isEmpty(),
              adbPath.isEmpty() ? tr("Not found in PATH or platform-tools") : QDir::toNativeSeparators(adbPath));

    if (androidHome.isEmpty()) {
        applyPill(m_androidHomeCheck, false, tr("ANDROID_HOME / ANDROID_SDK_ROOT not set"));
    } else if (!QDir(androidHome).exists()) {
        applyPill(m_androidHomeCheck, false,
                  tr("%1 points to missing directory: %2")
                      .arg(sdkVarName, QDir::toNativeSeparators(androidHome)));
    } else {
        applyPill(m_androidHomeCheck, true,
                  QStringLiteral("%1=%2").arg(sdkVarName, QDir::toNativeSeparators(androidHome)));
    }

    QString emulatorPath = QStandardPaths::findExecutable(QStringLiteral("emulator"));
    if (emulatorPath.isEmpty() && !androidHome.isEmpty()) {
        emulatorPath = QStandardPaths::findExecutable(
            QStringLiteral("emulator"), {QDir(androidHome).filePath(QStringLiteral("emulator"))});
    }
    if (emulatorPath.isEmpty()) {
        applyPill(m_avdCheck, false, tr("Android emulator command not found"));
    } else {
        m_avdCheck.detailLabel->setText(tr("Scanning installed virtual devices…"));
        auto *probe = new QProcess(this);
        connect(probe, &QProcess::finished, this, [this, probe, applyPill](int code) {
            const QStringList names = QString::fromUtf8(probe->readAllStandardOutput())
                .split(QLatin1Char('\n'), Qt::SkipEmptyParts);
            applyPill(m_avdCheck, code == 0 && !names.isEmpty(),
                names.isEmpty() ? tr("No installed AVDs") : names.join(QStringLiteral(", ")).trimmed());
            probe->deleteLater();
        });
        connect(probe, &QProcess::errorOccurred, this, [this, probe, applyPill](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) {
                applyPill(m_avdCheck, false, tr("Could not query Android emulator"));
                probe->deleteLater();
            }
        });
        probe->start(emulatorPath, {QStringLiteral("-list-avds")});
    }
}

void WelcomeWidget::setOnlineDevices(const QJsonArray &devices) {
    const int count = devices.size();
    m_devicesCheck.detailLabel->setText(count == 0
        ? tr("No online Android devices")
        : tr("%1 online Android device(s)").arg(count));
    m_devicesCheck.statusPill->setText(count == 0 ? tr("Idle") : tr("Ready"));
    m_devicesCheck.statusPill->setProperty("ready", count > 0);
    m_devicesCheck.statusPill->style()->unpolish(m_devicesCheck.statusPill);
    m_devicesCheck.statusPill->style()->polish(m_devicesCheck.statusPill);
}

bool WelcomeWidget::eventFilter(QObject *watched, QEvent *event) {
    if (watched == m_projectsList && event->type() == QEvent::KeyPress) {
        auto *keyEvent = static_cast<QKeyEvent *>(event);
        if (keyEvent->key() == Qt::Key_Return || keyEvent->key() == Qt::Key_Enter) {
            if (QListWidgetItem *item = m_projectsList->currentItem()) {
                const QString path = item->data(Qt::UserRole).toString();
                if (!path.isEmpty()) {
                    emit openProjectRequested(path);
                    return true;
                }
            }
        }
    }
    return QWidget::eventFilter(watched, event);
}
