#include "bottom_panel.h"

#include <QButtonGroup>
#include <QColor>
#include <QEvent>
#include <QFont>
#include <QFrame>
#include <QHBoxLayout>
#include <QIcon>
#include <QKeyEvent>
#include <QLabel>
#include <QLineEdit>
#include <QPainter>
#include <QPixmap>
#include <QPlainTextEdit>
#include <QPushButton>
#include <QScrollBar>
#include <QStackedWidget>
#include <QStyle>
#include <QTextCharFormat>
#include <QTextCursor>
#include <QToolButton>
#include <QVBoxLayout>

namespace {
QFont makeMonoFont() {
    QFont font(QStringLiteral("JetBrains Mono"));
    font.setFamilies({
        QStringLiteral("JetBrains Mono"),
        QStringLiteral("Cascadia Code"),
        QStringLiteral("Consolas"),
        QStringLiteral("monospace"),
    });
    font.setStyleHint(QFont::Monospace);
    font.setPixelSize(13);
    return font;
}

QPlainTextEdit *createConsoleView(const QString &objectName, QWidget *parent) {
    auto *view = new QPlainTextEdit(parent);
    view->setObjectName(objectName);
    view->setReadOnly(true);
    view->setMaximumBlockCount(4000);
    view->setFont(makeMonoFont());
    view->setFrameShape(QFrame::NoFrame);
    view->document()->setDocumentMargin(6);
    return view;
}

QIcon createLiveDotIcon() {
    QPixmap pixmap(12, 12);
    pixmap.fill(Qt::transparent);

    QPainter painter(&pixmap);
    painter.setRenderHint(QPainter::Antialiasing, true);
    painter.setPen(Qt::NoPen);

    painter.setBrush(QColor(16, 185, 129, 70));
    painter.drawEllipse(QPointF(6.0, 6.0), 5.0, 5.0);

    painter.setBrush(QColor(QStringLiteral("#10B981")));
    painter.drawEllipse(QPointF(6.0, 6.0), 3.0, 3.0);

    return QIcon(pixmap);
}

QTextCharFormat formatForLevel(const QString &level) {
    QTextCharFormat format;
    if (level == QLatin1String("error")) {
        format.setForeground(QColor(QStringLiteral("#F87171")));
    } else if (level == QLatin1String("warn") || level == QLatin1String("warning")) {
        format.setForeground(QColor(QStringLiteral("#FBBF24")));
    } else if (level == QLatin1String("success")) {
        format.setForeground(QColor(QStringLiteral("#34D399")));
    } else if (level == QLatin1String("debug")) {
        format.setForeground(QColor(QStringLiteral("#38BDF8")));
    } else {
        format.setForeground(QColor(QStringLiteral("#C4CBD6")));
    }
    return format;
}

void repolish(QWidget *widget) {
    if (!widget) return;
    widget->style()->unpolish(widget);
    widget->style()->polish(widget);
    widget->update();
}
} // namespace

BottomPanel::BottomPanel(QWidget *parent) : QWidget(parent) {
    setObjectName(QStringLiteral("bottomPanel"));
    setAttribute(Qt::WA_StyledBackground, true);

    auto *rootLayout = new QVBoxLayout(this);
    rootLayout->setContentsMargins(0, 0, 0, 0);
    rootLayout->setSpacing(0);

    // Header bar
    auto *header = new QFrame(this);
    header->setObjectName(QStringLiteral("bottomPanelHeader"));
    header->setFrameShape(QFrame::NoFrame);
    header->setFixedHeight(34);

    auto *headerLayout = new QHBoxLayout(header);
    headerLayout->setContentsMargins(8, 0, 8, 0);
    headerLayout->setSpacing(4);

    m_tabGroup = new QButtonGroup(this);
    m_tabGroup->setExclusive(true);

    const auto makeTabButton = [this, header](int index, const QString &text, const QString &iconPath = {}) {
        auto *button = new QPushButton(text, header);
        button->setObjectName(QStringLiteral("bottomTabButton"));
        button->setProperty("tab", true);
        button->setCheckable(true);
        button->setChecked(index == 0);
        button->setCursor(Qt::PointingHandCursor);
        button->setFocusPolicy(Qt::NoFocus);
        if (!iconPath.isEmpty()) {
            button->setIcon(QIcon(iconPath));
            button->setIconSize(QSize(13, 13));
        }
        m_tabGroup->addButton(button, index);
        m_tabButtons[static_cast<std::size_t>(index)] = button;
        return button;
    };

    headerLayout->addWidget(makeTabButton(0, tr("Metro Bundler")));
    headerLayout->addWidget(makeTabButton(1, tr("Android Logcat")));
    headerLayout->addWidget(makeTabButton(2, tr("Terminal"), QStringLiteral(":/icons/terminal.svg")));

    headerLayout->addStretch(1);

    // Right-side log filter & clear controls (visible for Metro & Logcat tabs)
    m_logControls = new QWidget(header);
    auto *controlsLayout = new QHBoxLayout(m_logControls);
    controlsLayout->setContentsMargins(0, 0, 0, 0);
    controlsLayout->setSpacing(6);

    m_logFilterInput = new QLineEdit(m_logControls);
    m_logFilterInput->setObjectName(QStringLiteral("logFilterInput"));
    m_logFilterInput->setPlaceholderText(tr("Filter logs..."));
    m_logFilterInput->setClearButtonEnabled(true);
    m_logFilterInput->addAction(QIcon(QStringLiteral(":/icons/search.svg")), QLineEdit::LeadingPosition);
    m_logFilterInput->setMinimumWidth(160);
    m_logFilterInput->setMaximumWidth(240);
    controlsLayout->addWidget(m_logFilterInput);

    m_clearButton = new QToolButton(m_logControls);
    m_clearButton->setObjectName(QStringLiteral("iconButton"));
    m_clearButton->setIcon(QIcon(QStringLiteral(":/icons/trash.svg")));
    m_clearButton->setIconSize(QSize(14, 14));
    m_clearButton->setCursor(Qt::PointingHandCursor);
    m_clearButton->setFocusPolicy(Qt::NoFocus);
    m_clearButton->setToolTip(tr("Clear Output"));
    connect(m_clearButton, &QToolButton::clicked, this, &BottomPanel::clearActiveConsole);
    controlsLayout->addWidget(m_clearButton);

    headerLayout->addWidget(m_logControls);
    rootLayout->addWidget(header);

    // Stacked views
    m_stack = new QStackedWidget(this);
    m_metroConsole = createConsoleView(QStringLiteral("consoleView"), m_stack);
    m_logcatConsole = createConsoleView(QStringLiteral("consoleView"), m_stack);
    m_metroConsole->setPlaceholderText(tr("Metro is stopped. Start Metro to see Expo bundler output."));
    m_logcatConsole->setPlaceholderText(tr("Connect an Android device to stream Logcat."));

    auto *terminalPage = new QWidget(m_stack);
    auto *terminalLayout = new QVBoxLayout(terminalPage);
    terminalLayout->setContentsMargins(0, 0, 0, 0);
    terminalLayout->setSpacing(0);

    m_terminalConsole = createConsoleView(QStringLiteral("terminalView"), terminalPage);
    terminalLayout->addWidget(m_terminalConsole, 1);

    auto *promptBar = new QFrame(terminalPage);
    promptBar->setObjectName(QStringLiteral("terminalPromptBar"));
    promptBar->setFrameShape(QFrame::NoFrame);
    auto *promptLayout = new QHBoxLayout(promptBar);
    promptLayout->setContentsMargins(10, 6, 10, 6);
    promptLayout->setSpacing(8);

    m_promptLabel = new QLabel(QString::fromUtf8("\xE2\x9D\xAF"), promptBar);
    m_promptLabel->setObjectName(QStringLiteral("terminalPromptLabel"));
    QFont promptFont = makeMonoFont();
    promptFont.setWeight(QFont::Bold);
    m_promptLabel->setFont(promptFont);
    m_promptLabel->setProperty("running", false);
    promptLayout->addWidget(m_promptLabel);

    m_terminalInput = new QLineEdit(promptBar);
    m_terminalInput->setObjectName(QStringLiteral("terminalInput"));
    m_terminalInput->setPlaceholderText(tr("Type a command and press Enter..."));
    m_terminalInput->setFont(makeMonoFont());
    m_terminalInput->installEventFilter(this);
    promptLayout->addWidget(m_terminalInput, 1);

    m_startShellButton = new QPushButton(QIcon(QStringLiteral(":/icons/play.svg")), tr("Start Shell"), promptBar);
    m_startShellButton->setObjectName(QStringLiteral("successButton"));
    m_startShellButton->setProperty("accent", QStringLiteral("success"));
    m_startShellButton->setIconSize(QSize(13, 13));
    m_startShellButton->setCursor(Qt::PointingHandCursor);
    m_startShellButton->setFocusPolicy(Qt::NoFocus);
    connect(m_startShellButton, &QPushButton::clicked, this, &BottomPanel::terminalStartRequested);
    promptLayout->addWidget(m_startShellButton);

    m_stopShellButton = new QPushButton(QIcon(QStringLiteral(":/icons/stop.svg")), tr("Stop"), promptBar);
    m_stopShellButton->setObjectName(QStringLiteral("dangerButton"));
    m_stopShellButton->setProperty("accent", QStringLiteral("danger"));
    m_stopShellButton->setIconSize(QSize(13, 13));
    m_stopShellButton->setCursor(Qt::PointingHandCursor);
    m_stopShellButton->setFocusPolicy(Qt::NoFocus);
    m_stopShellButton->setEnabled(false);
    connect(m_stopShellButton, &QPushButton::clicked, this, &BottomPanel::terminalStopRequested);
    promptLayout->addWidget(m_stopShellButton);

    terminalLayout->addWidget(promptBar);

    m_stack->addWidget(m_metroConsole);
    m_stack->addWidget(m_logcatConsole);
    m_stack->addWidget(terminalPage);
    rootLayout->addWidget(m_stack, 1);

    connect(m_tabGroup, &QButtonGroup::idClicked, this, &BottomPanel::setCurrentTab);

    connect(m_logFilterInput, &QLineEdit::textChanged, this, [this] {
        if (m_currentTab == 0 || m_currentTab == 1) {
            rebuildConsole(m_currentTab);
        }
    });

    connect(m_terminalInput, &QLineEdit::returnPressed, this, [this] {
        if (!m_terminalRunning) {
            emit terminalStartRequested();
            return;
        }
        const QString cmd = m_terminalInput->text();
        m_terminalInput->clear();
        emit terminalCommandEntered(cmd);
    });
}

QPlainTextEdit *BottomPanel::consoleAt(int tabIndex) const {
    if (tabIndex == 0) return m_metroConsole;
    if (tabIndex == 1) return m_logcatConsole;
    if (tabIndex == 2) return m_terminalConsole;
    return nullptr;
}

void BottomPanel::appendFormattedLine(QPlainTextEdit *view, const QString &text, const QString &level) const {
    if (!view) return;
    const bool follow = view->textCursor().atEnd()
        || view->verticalScrollBar()->value() >= view->verticalScrollBar()->maximum() - 4;
    QTextCursor position(view->document());
    position.movePosition(QTextCursor::End);
    if (!position.atStart()) position.insertBlock();
    position.insertText(text, formatForLevel(level));
    if (follow) {
        view->setTextCursor(position);
        view->ensureCursorVisible();
    }
}

void BottomPanel::appendConsoleLine(int tabIndex, const QString &text, const QString &level) {
    if (tabIndex == 2) {
        appendFormattedLine(m_terminalConsole, text, level);
        return;
    }
    if (tabIndex < 0 || tabIndex > 1) return;

    const auto idx = static_cast<std::size_t>(tabIndex);
    auto &buffer = m_logBuffers[idx];
    buffer.push_back(LogEntry{text, level});
    while (buffer.size() > kMaxLogLines) {
        buffer.pop_front();
    }

    const QString filter = m_logFilterInput->text();
    if (m_appliedFilters[idx] != filter) {
        if (m_currentTab == tabIndex) {
            rebuildConsole(tabIndex);
        }
        return;
    }

    if (filter.isEmpty() || text.contains(filter, Qt::CaseInsensitive)) {
        appendFormattedLine(consoleAt(tabIndex), text, level);
    }
}

void BottomPanel::appendTerminalText(const QString &text) {
    if (text.isEmpty()) return;
    QTextCursor cursor(m_terminalConsole->document());
    cursor.movePosition(QTextCursor::End);
    cursor.insertText(text);
    m_terminalConsole->setTextCursor(cursor);
    m_terminalConsole->ensureCursorVisible();
}

void BottomPanel::clearActiveConsole() {
    if (m_currentTab == 0 || m_currentTab == 1) {
        const auto idx = static_cast<std::size_t>(m_currentTab);
        m_logBuffers[idx].clear();
        m_appliedFilters[idx] = m_logFilterInput->text();
        if (auto *view = consoleAt(m_currentTab)) {
            view->clear();
        }
        return;
    }
    if (m_currentTab == 2) {
        clearTerminal();
    }
}

void BottomPanel::clearTerminal() {
    m_terminalConsole->clear();
}

void BottomPanel::setCurrentTab(int index) {
    if (index < 0 || index > 2) return;

    m_tabButtons[static_cast<std::size_t>(index)]->setChecked(true);
    m_stack->setCurrentIndex(index);
    m_logControls->setVisible(index != 2);

    if (index == 0 || index == 1) {
        const auto idx = static_cast<std::size_t>(index);
        if (m_appliedFilters[idx] != m_logFilterInput->text()) {
            rebuildConsole(index);
        }
    }

    if (m_currentTab != index) {
        m_currentTab = index;
        emit currentTabChanged(index);
    }

    if (index == 2) {
        m_terminalInput->setFocus();
    }
}

void BottomPanel::setMetroRunning(bool running) {
    m_metroRunning = running;
    m_metroConsole->setPlaceholderText(running
        ? tr("Waiting for Metro output…")
        : tr("Metro is stopped. Start Metro to see Expo bundler output."));
    QPushButton *metroTab = m_tabButtons[0];
    metroTab->setIcon(running ? createLiveDotIcon() : QIcon());
    metroTab->setIconSize(QSize(12, 12));
    metroTab->setProperty("metroRunning", running);
    metroTab->setProperty("running", running);
    metroTab->setToolTip(running ? tr("Metro Bundler (running)") : tr("Metro Bundler (stopped)"));
    repolish(metroTab);
}

void BottomPanel::setTerminalRunning(bool running) {
    m_terminalRunning = running;
    m_startShellButton->setEnabled(!running);
    m_stopShellButton->setEnabled(running);
    m_promptLabel->setProperty("running", running);
    repolish(m_promptLabel);
}

void BottomPanel::rebuildConsole(int tabIndex) {
    if (tabIndex < 0 || tabIndex > 1) return;

    QPlainTextEdit *view = consoleAt(tabIndex);
    if (!view) return;

    const auto idx = static_cast<std::size_t>(tabIndex);
    const QString filter = m_logFilterInput->text();
    m_appliedFilters[idx] = filter;

    view->setUpdatesEnabled(false);
    view->clear();

    QTextCursor cursor(view->document());
    cursor.movePosition(QTextCursor::End);

    for (const auto &entry : m_logBuffers[idx]) {
        if (!filter.isEmpty() && !entry.text.contains(filter, Qt::CaseInsensitive)) {
            continue;
        }
        if (!cursor.atStart()) {
            cursor.insertBlock();
        }
        cursor.insertText(entry.text, formatForLevel(entry.level));
    }

    view->setTextCursor(cursor);
    view->setUpdatesEnabled(true);
    view->ensureCursorVisible();
}

bool BottomPanel::eventFilter(QObject *object, QEvent *event) {
    if (object == m_terminalInput && m_terminalRunning && event->type() == QEvent::KeyPress) {
        auto *key = static_cast<QKeyEvent *>(event);
        if (key->key() == Qt::Key_C && key->modifiers() == Qt::ControlModifier && !m_terminalInput->hasSelectedText()) {
            emit terminalCtrlCRequested();
            return true;
        }
    }
    return QWidget::eventFilter(object, event);
}
