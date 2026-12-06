#include "editor_workspace.h"
#include "editor.h"

#include <QCursor>
#include <QDir>
#include <QEvent>
#include <QFileInfo>
#include <QFont>
#include <QHBoxLayout>
#include <QIcon>
#include <QLabel>
#include <QMouseEvent>
#include <QPushButton>
#include <QSignalBlocker>
#include <QStackedWidget>
#include <QStyle>
#include <QTabBar>
#include <QTextCursor>
#include <QTextDocument>
#include <QToolButton>
#include <QVBoxLayout>

namespace {
QString iconPathForFile(const QString &relativePath) {
    const QString suffix = QFileInfo(relativePath).suffix().toLower();
    if (suffix == QLatin1String("tsx") || suffix == QLatin1String("jsx"))
        return QStringLiteral(":/icons/file-tsx.svg");
    if (suffix == QLatin1String("ts") || suffix == QLatin1String("mts") || suffix == QLatin1String("cts"))
        return QStringLiteral(":/icons/file-ts.svg");
    if (suffix == QLatin1String("js") || suffix == QLatin1String("mjs") || suffix == QLatin1String("cjs"))
        return QStringLiteral(":/icons/file-js.svg");
    if (suffix == QLatin1String("json"))
        return QStringLiteral(":/icons/file-json.svg");
    if (suffix == QLatin1String("css") || suffix == QLatin1String("scss"))
        return QStringLiteral(":/icons/file-css.svg");
    if (suffix == QLatin1String("md") || suffix == QLatin1String("mdx"))
        return QStringLiteral(":/icons/file-md.svg");
    if (suffix == QLatin1String("png") || suffix == QLatin1String("jpg") || suffix == QLatin1String("jpeg") ||
        suffix == QLatin1String("svg") || suffix == QLatin1String("webp") || suffix == QLatin1String("gif"))
        return QStringLiteral(":/icons/file-image.svg");
    return QStringLiteral(":/icons/file-generic.svg");
}

QIcon iconForFile(const QString &relativePath) {
    return QIcon(iconPathForFile(relativePath));
}

class EditorTabBar final : public QTabBar {
public:
    explicit EditorTabBar(QWidget *parent = nullptr)
        : QTabBar(parent),
          m_closeIcon(QStringLiteral(":/icons/close.svg")),
          m_closeSide(static_cast<QTabBar::ButtonPosition>(
              style()->styleHint(QStyle::SH_TabBar_CloseButtonPosition, nullptr, this))) {
        setObjectName(QStringLiteral("editorTabBar"));
        setFixedHeight(32);
        setExpanding(false);
        setMovable(true);
        setTabsClosable(true);
        setDocumentMode(true);
        setDrawBase(false);
        setUsesScrollButtons(true);
        setElideMode(Qt::ElideRight);
        setIconSize(QSize(14, 14));
        setMouseTracking(true);
        for (auto *button : findChildren<QToolButton *>()) {
            const bool previous = button->arrowType() == Qt::LeftArrow;
            button->setToolTip(previous ? tr("Scroll to previous tabs") : tr("Scroll to next tabs"));
            button->setAccessibleName(button->toolTip());
        }

        connect(this, &QTabBar::currentChanged, this, [this](int) { updateCloseButtons(); });
        connect(this, &QTabBar::tabMoved, this, [this](int, int) { updateCloseButtons(); });
    }

    void attachCloseButton(int index) {
        if (auto *existing = tabButton(index, m_closeSide)) {
            setTabButton(index, m_closeSide, nullptr);
            existing->hide();
            existing->deleteLater();
        }

        auto *btn = new QToolButton(this);
        btn->setObjectName(QStringLiteral("editorTabCloseButton"));
        btn->setFixedSize(18, 18);
        btn->setIconSize(QSize(11, 11));
        btn->setAutoRaise(true);
        btn->setFocusPolicy(Qt::StrongFocus);
        btn->setCursor(Qt::PointingHandCursor);
        btn->installEventFilter(this);

        connect(btn, &QToolButton::clicked, this, [this, btn] {
            for (int i = 0; i < count(); ++i) {
                if (tabButton(i, m_closeSide) == btn) {
                    emit tabCloseRequested(i);
                    break;
                }
            }
        });

        setTabButton(index, m_closeSide, btn);
        updateCloseButtons();
    }

protected:
    void mouseMoveEvent(QMouseEvent *event) override {
        const int idx = tabAt(event->pos());
        if (idx != m_hoveredTab) {
            m_hoveredTab = idx;
            updateCloseButtons();
        }
        QTabBar::mouseMoveEvent(event);
    }

    void leaveEvent(QEvent *event) override {
        QTabBar::leaveEvent(event);
        refreshHoverFromCursor();
    }

    void mouseReleaseEvent(QMouseEvent *event) override {
        if (event->button() == Qt::MiddleButton) {
            const int idx = tabAt(event->pos());
            if (idx >= 0) {
                emit tabCloseRequested(idx);
                event->accept();
                return;
            }
        }
        QTabBar::mouseReleaseEvent(event);
    }

    bool eventFilter(QObject *watched, QEvent *event) override {
        if (event->type() == QEvent::Enter) {
            for (int i = 0; i < count(); ++i) {
                if (tabButton(i, m_closeSide) == watched) {
                    if (m_hoveredTab != i) {
                        m_hoveredTab = i;
                        updateCloseButtons();
                    }
                    break;
                }
            }
        } else if (event->type() == QEvent::Leave) {
            refreshHoverFromCursor();
        }
        return QTabBar::eventFilter(watched, event);
    }

private:
    void refreshHoverFromCursor() {
        const QPoint localPos = mapFromGlobal(QCursor::pos());
        const int idx = rect().contains(localPos) ? tabAt(localPos) : -1;
        if (idx != m_hoveredTab) {
            m_hoveredTab = idx;
            updateCloseButtons();
        }
    }

    void updateCloseButtons() {
        for (int i = 0; i < count(); ++i) {
            if (auto *btn = qobject_cast<QToolButton *>(tabButton(i, m_closeSide))) {
                const bool visible = (i == currentIndex() || i == m_hoveredTab);
                btn->setIcon(visible ? m_closeIcon : QIcon());
                btn->setToolTip(tr("Close %1").arg(tabText(i)));
                btn->setAccessibleName(btn->toolTip());
                btn->setEnabled(visible);
            }
        }
    }

    QIcon m_closeIcon;
    QTabBar::ButtonPosition m_closeSide;
    int m_hoveredTab = -1;
};
}

EditorWorkspace::EditorWorkspace(QWidget *parent)
    : QWidget(parent),
      m_tabBar(new EditorTabBar(this)),
      m_breadcrumbBar(new QWidget(this)),
      m_breadcrumbIcon(new QLabel(m_breadcrumbBar)),
      m_breadcrumbText(new QLabel(m_breadcrumbBar)),
      m_stack(new QStackedWidget(this)),
      m_emptyState(new QWidget(this)) {
    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->setSpacing(0);

    m_breadcrumbBar->setObjectName(QStringLiteral("breadcrumbBar"));
    m_breadcrumbBar->setAttribute(Qt::WA_StyledBackground, true);
    m_breadcrumbBar->setFixedHeight(22);
    auto *breadcrumbLayout = new QHBoxLayout(m_breadcrumbBar);
    breadcrumbLayout->setContentsMargins(12, 0, 12, 0);
    breadcrumbLayout->setSpacing(6);
    m_breadcrumbIcon->setFixedSize(14, 14);
    m_breadcrumbText->setTextFormat(Qt::RichText);
    m_breadcrumbText->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
    breadcrumbLayout->addWidget(m_breadcrumbIcon);
    breadcrumbLayout->addWidget(m_breadcrumbText, 1);

    m_emptyState->setObjectName(QStringLiteral("editorEmptyState"));
    m_emptyState->setAttribute(Qt::WA_StyledBackground, true);
    auto *emptyLayout = new QVBoxLayout(m_emptyState);
    emptyLayout->setContentsMargins(32, 32, 32, 32);
    emptyLayout->setSpacing(12);
    emptyLayout->addStretch(1);

    auto *logoLabel = new QLabel(m_emptyState);
    logoLabel->setObjectName(QStringLiteral("emptyLogo"));
    logoLabel->setPixmap(QIcon(QStringLiteral(":/icons/nativecore.svg")).pixmap(40, 40));
    logoLabel->setAlignment(Qt::AlignCenter);
    emptyLayout->addWidget(logoLabel, 0, Qt::AlignHCenter);

    m_emptyTitle = new QLabel(tr("Open an Expo or React Native workspace"), m_emptyState);
    m_emptyTitle->setObjectName(QStringLiteral("emptyTitle"));
    m_emptyTitle->setAlignment(Qt::AlignCenter);
    QFont titleFont = m_emptyTitle->font();
    titleFont.setPixelSize(18);
    titleFont.setWeight(QFont::DemiBold);
    m_emptyTitle->setFont(titleFont);
    emptyLayout->addWidget(m_emptyTitle, 0, Qt::AlignHCenter);

    m_emptySubtitle = new QLabel(
        tr("Select a project directory to browse source files, inspect Expo Router routes, and preview your app."),
        m_emptyState);
    m_emptySubtitle->setObjectName(QStringLiteral("emptySubtitle"));
    m_emptySubtitle->setAlignment(Qt::AlignCenter);
    m_emptySubtitle->setWordWrap(true);
    m_emptySubtitle->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Minimum);
    m_emptySubtitle->setMinimumWidth(360);
    emptyLayout->addWidget(m_emptySubtitle);

    emptyLayout->addSpacing(4);

    m_emptyOpenButton = new QPushButton(tr("Open Workspace"), m_emptyState);
    m_emptyOpenButton->setObjectName(QStringLiteral("primaryButton"));
    m_emptyOpenButton->setProperty("accent", QStringLiteral("primary"));
    m_emptyOpenButton->setCursor(Qt::PointingHandCursor);
    connect(m_emptyOpenButton, &QPushButton::clicked, this, &EditorWorkspace::openWorkspaceRequested);
    emptyLayout->addWidget(m_emptyOpenButton, 0, Qt::AlignHCenter);

    emptyLayout->addStretch(1);

    m_stack->addWidget(m_emptyState);

    auto *tabRow = new QWidget(this);
    tabRow->setObjectName(QStringLiteral("editorTabRow"));
    tabRow->setAttribute(Qt::WA_StyledBackground, true);
    tabRow->setFixedHeight(32);
    auto *tabRowLayout = new QHBoxLayout(tabRow);
    tabRowLayout->setContentsMargins(0, 0, 0, 0);
    tabRowLayout->setSpacing(0);
    m_tabBar->setParent(tabRow);
    tabRowLayout->addWidget(m_tabBar, 1);

    rootLayout->addWidget(tabRow);
    rootLayout->addWidget(m_breadcrumbBar);
    rootLayout->addWidget(m_stack, 1);

    tabRow->setVisible(false);
    m_breadcrumbBar->setVisible(false);

    connect(m_tabBar, &QTabBar::currentChanged, this, [this](int) { updateActiveView(); });
    connect(m_tabBar, &QTabBar::tabCloseRequested, this, [this](int index) {
        emit tabCloseRequested(index);
        if (auto *ed = editorAt(index)) emit closeRequested(ed, index);
    });
}

Editor *EditorWorkspace::openEditor(const QString &relativePath, const QString &content) {
    if (focusIfOpen(relativePath)) return currentEditor();

    auto *editor = new Editor(relativePath, content, this);
    m_stack->addWidget(editor);

    const QString fileName = QFileInfo(relativePath).fileName();
    const QString label = fileName.isEmpty() ? relativePath : fileName;

    const int index = m_tabBar->addTab(iconForFile(relativePath), label);
    m_tabBar->setTabData(index, QVariant::fromValue<QObject *>(editor));
    m_tabBar->setTabToolTip(index, relativePath);
    static_cast<EditorTabBar *>(m_tabBar)->attachCloseButton(index);

    connect(editor->document(), &QTextDocument::modificationChanged, editor, [this, editor, label](bool dirty) {
        const int idx = indexOf(editor);
        if (idx >= 0) {
            m_tabBar->setTabText(idx, dirty ? label + QStringLiteral("  \u25CF") : label);
        }
    });

    connect(editor, &Editor::cursorPositionChanged, editor, [this, editor] {
        if (currentEditor() == editor) {
            emit cursorInfoChanged(cursorTextFor(editor));
        }
    });

    if (auto *tabRow = m_tabBar->parentWidget()) {
        tabRow->setVisible(true);
    }
    m_tabBar->setCurrentIndex(index);
    updateActiveView();
    emit tabCountChanged(count());
    editor->setFocus();
    return editor;
}

bool EditorWorkspace::focusIfOpen(const QString &relativePath) {
    for (int i = 0; i < m_tabBar->count(); ++i) {
        if (auto *editor = editorAt(i); editor && editor->path == relativePath) {
            m_tabBar->setCurrentIndex(i);
            editor->setFocus();
            return true;
        }
    }
    return false;
}

Editor *EditorWorkspace::currentEditor() const {
    return editorAt(m_tabBar->currentIndex());
}

int EditorWorkspace::count() const {
    return m_tabBar->count();
}

int EditorWorkspace::currentIndex() const {
    return m_tabBar->currentIndex();
}

Editor *EditorWorkspace::editorAt(int index) const {
    if (index < 0 || index >= m_tabBar->count()) return nullptr;
    return qobject_cast<Editor *>(m_tabBar->tabData(index).value<QObject *>());
}

int EditorWorkspace::indexOf(Editor *editor) const {
    if (!editor) return -1;
    for (int i = 0; i < m_tabBar->count(); ++i) {
        if (editorAt(i) == editor) return i;
    }
    return -1;
}

void EditorWorkspace::closeTab(int index) {
    if (index < 0 || index >= m_tabBar->count()) return;

    auto *editor = editorAt(index);
    m_tabBar->removeTab(index);
    if (editor) {
        m_stack->removeWidget(editor);
        editor->deleteLater();
    }

    updateActiveView();
    emit tabCountChanged(count());
}

void EditorWorkspace::closeCurrentTab() {
    const int index = m_tabBar->currentIndex();
    if (index < 0) return;
    emit tabCloseRequested(index);
    if (auto *ed = editorAt(index)) emit closeRequested(ed, index);
}

void EditorWorkspace::clearAll() {
    {
        const QSignalBlocker blocker(m_tabBar);
        while (m_tabBar->count() > 0) {
            auto *editor = editorAt(0);
            m_tabBar->removeTab(0);
            if (editor) {
                m_stack->removeWidget(editor);
                editor->deleteLater();
            }
        }
    }
    updateActiveView();
    emit tabCountChanged(0);
}

void EditorWorkspace::setSwitching(bool switching) {
    m_switching = switching;
    setEnabled(!switching);
}

void EditorWorkspace::setWorkspaceOpen(bool open) {
    m_emptyTitle->setText(open ? tr("No file open") : tr("Open an Expo or React Native workspace"));
    m_emptySubtitle->setText(open
        ? tr("Select a source file in Project or Expo Router to begin editing.")
        : tr("Select a project directory to browse source files, inspect Expo Router routes, and preview your app."));
    m_emptyOpenButton->setVisible(!open);
}

void EditorWorkspace::updateActiveView() {
    auto *editor = currentEditor();
    const bool hasTabs = (editor != nullptr);
    if (auto *tabRow = m_tabBar->parentWidget()) {
        tabRow->setVisible(hasTabs);
    }
    m_breadcrumbBar->setVisible(hasTabs);

    if (hasTabs) {
        m_stack->setCurrentWidget(editor);
        updateBreadcrumb(editor->path);
        emit cursorInfoChanged(cursorTextFor(editor));
    } else {
        m_stack->setCurrentWidget(m_emptyState);
        m_breadcrumbIcon->clear();
        m_breadcrumbText->clear();
        emit cursorInfoChanged(QString());
    }
}

void EditorWorkspace::updateBreadcrumb(const QString &relativePath) {
    m_breadcrumbIcon->setPixmap(iconForFile(relativePath).pixmap(14, 14));

    const QString normalized = QDir::fromNativeSeparators(relativePath);
    const QStringList parts = normalized.split(QLatin1Char('/'), Qt::SkipEmptyParts);
    if (parts.isEmpty()) {
        m_breadcrumbText->setText(normalized.toHtmlEscaped());
        return;
    }

    QStringList htmlParts;
    htmlParts.reserve(parts.size());
    for (int i = 0; i < parts.size(); ++i) {
        const QString escaped = parts.at(i).toHtmlEscaped();
        if (i + 1 < parts.size()) {
            htmlParts.append(QStringLiteral("<span style=\"color:#89939C;\">%1</span>").arg(escaped));
        } else {
            htmlParts.append(QStringLiteral("<span style=\"color:#E7EDF4;\">%1</span>").arg(escaped));
        }
    }
    m_breadcrumbText->setText(htmlParts.join(QStringLiteral("<span style=\"color:#687481;\"> &gt; </span>")));
}

QString EditorWorkspace::cursorTextFor(const Editor *editor) const {
    if (!editor) return QString();
    const QTextCursor cursor = editor->textCursor();
    return tr("Ln %1, Col %2").arg(cursor.blockNumber() + 1).arg(cursor.positionInBlock() + 1);
}
