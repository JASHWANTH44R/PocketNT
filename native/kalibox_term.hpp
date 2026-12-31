#pragma once

#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <vector>

namespace kalibox {

inline constexpr uint8_t ATTR_BOLD = 1;
inline constexpr uint8_t ATTR_DIM = 2;
inline constexpr uint8_t ATTR_ITALIC = 4;
inline constexpr uint8_t ATTR_UNDERLINE = 8;
inline constexpr uint8_t ATTR_INVERSE = 16;
inline constexpr uint8_t ATTR_STRIKE = 32;

inline constexpr uint32_t DEFAULT_FG = 0xFFE2E8F0u;
inline constexpr uint32_t DEFAULT_BG = 0xFF0B1220u;

struct TermEvents {
    std::vector<std::string> replies;
    std::vector<std::string> titles;
};

struct TermRow {
    std::vector<uint16_t> ch;
    std::vector<uint32_t> fg;
    std::vector<uint32_t> bg;
    std::vector<uint8_t> attr;

    explicit TermRow(int cols = 0);
    void clear(uint32_t f, uint32_t b);
    void clearRange(int from, int to, uint32_t f, uint32_t b);
};

/**
 * Thread-safe C++20 VT100 / ANSI / xterm-256color / 24-bit truecolor terminal engine.
 * Uses std::deque for O(1) random-access scrollback reads during Android Canvas rendering.
 */
class TermEngine {
public:
    TermEngine(int rows, int cols, int maxScrollback);

    int rows() const;
    int cols() const;
    int cursorRow() const;
    int cursorCol() const;
    bool cursorVisible() const;
    bool appCursorKeys() const;
    bool bracketedPaste() const;
    int scrollbackSize() const;
    std::string title() const;

    void resize(int newRows, int newCols);
    void reset();
    void clearScreenKeepCursor();

    TermEvents appendBytes(const uint8_t* data, size_t len);
    int readLine(int scrollOffsetFromBottom, int screenRow,
                 uint16_t* outCh, uint32_t* outFg, uint32_t* outBg,
                 uint8_t* outAttr, int maxCols) const;

    std::string visibleText() const;
    std::string allText() const;

private:
    enum class State { Ground, Esc, Csi, Osc, OscEsc, Charset };

    void processChar(uint16_t c, TermEvents& ev);
    void handleGround(uint16_t c);
    void handleEsc(uint16_t c);
    void putChar(uint16_t c);
    void lineFeed();
    void reverseIndex();
    void scrollUp(int top, int bottom, int count, bool recordHistory);
    void scrollDown(int top, int bottom, int count);
    void saveCursor();
    void restoreCursor();
    void dispatchOsc(const std::string& body, TermEvents& ev);
    void dispatchCsi(const std::string& body, uint16_t finalCh, TermEvents& ev);
    void setDecPrivateMode(const std::vector<int>& params, bool enable);
    void eraseDisplay(int mode);
    void eraseLine(int mode);
    void deleteChars(int n);
    void insertChars(int n);
    void applySgr(const std::vector<int>& params);
    void resetLocked();

    static std::vector<TermRow> makeScreen(int rows, int cols);
    static std::vector<TermRow> resizeGrid(const std::vector<TermRow>& old, int newRows, int newCols);
    static std::vector<int> parseParams(const std::string& raw);
    static int paramArg(const std::vector<int>& params, size_t idx, int def);
    static std::string joinRows(const std::vector<const TermRow*>& list);

    mutable std::mutex mu_;
    int cols_;
    int rows_;
    int maxScrollback_;

    std::vector<TermRow> screen_;
    std::vector<TermRow> altScreen_;
    std::deque<TermRow> scrollback_;

    int cx_ = 0;
    int cy_ = 0;
    int savedCx_ = 0;
    int savedCy_ = 0;
    uint32_t savedFg_ = DEFAULT_FG;
    uint32_t savedBg_ = DEFAULT_BG;
    uint8_t savedAttr_ = 0;

    uint32_t curFg_ = DEFAULT_FG;
    uint32_t curBg_ = DEFAULT_BG;
    uint8_t curAttr_ = 0;

    int scrollTop_ = 0;
    int scrollBottom_ = 0;
    bool altActive_ = false;
    bool wrapNext_ = false;
    bool autoWrap_ = true;
    bool cursorVisible_ = true;
    bool appCursorKeys_ = false;
    bool bracketedPaste_ = false;
    std::string title_ = "Kali";

    uint32_t utf8Code_ = 0;
    int utf8Remaining_ = 0;
    State state_ = State::Ground;
    std::string seq_;
};

} // namespace kalibox
