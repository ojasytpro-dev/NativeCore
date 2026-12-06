#pragma once

#include <QString>
#include <QWidget>

#include <array>
#include <deque>

class QButtonGroup;
class QLabel;
class QLineEdit;
class QPlainTextEdit;
class QPushButton;
class QStackedWidget;
class QToolButton;

class BottomPanel final : public QWidget {
    Q_OBJECT

public:
    explicit BottomPanel(QWidget *parent = nullptr);

    void appendConsoleLine(int tabIndex, const QString &text, const QString &level = {});
    void appendTerminalText(const QString &text);
    void clearActiveConsole();
    void clearTerminal();

    void setCurrentTab(int index);
    int currentTab() const { return m_currentTab; }

    void setMetroRunning(bool running);
    void setTerminalRunning(bool running);

    QLineEdit *terminalInput() const { return m_terminalInput; }
    QPlainTextEdit *metroConsole() const { return m_metroConsole; }
    QPlainTextEdit *logcatConsole() const { return m_logcatConsole; }
    QPlainTextEdit *terminalConsole() const { return m_terminalConsole; }

signals:
    void currentTabChanged(int index);
    void terminalCommandEntered(const QString &cmd);
    void terminalStartRequested();
    void terminalStopRequested();
    void terminalCtrlCRequested();

protected:
    bool eventFilter(QObject *object, QEvent *event) override;

private:
    struct LogEntry {
        QString text;
        QString level;
    };

    static constexpr std::size_t kMaxLogLines = 4000;

    QPlainTextEdit *consoleAt(int tabIndex) const;
    void rebuildConsole(int tabIndex);
    void appendFormattedLine(QPlainTextEdit *view, const QString &text, const QString &level) const;

    QButtonGroup *m_tabGroup = nullptr;
    std::array<QPushButton *, 3> m_tabButtons{};
    QWidget *m_logControls = nullptr;
    QLineEdit *m_logFilterInput = nullptr;
    QToolButton *m_clearButton = nullptr;

    QStackedWidget *m_stack = nullptr;
    QPlainTextEdit *m_metroConsole = nullptr;
    QPlainTextEdit *m_logcatConsole = nullptr;
    QPlainTextEdit *m_terminalConsole = nullptr;

    QLabel *m_promptLabel = nullptr;
    QLineEdit *m_terminalInput = nullptr;
    QPushButton *m_startShellButton = nullptr;
    QPushButton *m_stopShellButton = nullptr;

    std::array<std::deque<LogEntry>, 2> m_logBuffers;
    std::array<QString, 2> m_appliedFilters;

    int m_currentTab = 0;
    bool m_metroRunning = false;
    bool m_terminalRunning = false;
};
