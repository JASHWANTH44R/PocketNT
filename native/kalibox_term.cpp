#include "kalibox_term.hpp"

#include <algorithm>
#include <array>
#include <charconv>
#include <cstdlib>

namespace kalibox {
namespace {

constexpr std::array<uint32_t, 16> kPalette16 = {
    0xFF0F172Au, 0xFFEF4444u, 0xFF22C55Eu, 0xFFEAB308u,
    0xFF3B82F6u, 0xFFA855F7u, 0xFF06B6D4u, 0xFFCBD5E1u,
    0xFF475569u, 0xFFF87171u, 0xFF4ADE80u, 0xFFFACC15u,
    0xFF60A5FAu, 0xFFC084FCu, 0xFF22D3EEu, 0xFFF8FAFCu,
};

constexpr std::array<uint32_t, 256> build256Palette() {
    std::array<uint32_t, 256> p{};
    for (size_t i = 0; i < 16; ++i) p[i] = kPalette16[i];
    constexpr std::array<uint32_t, 6> steps = {0, 95, 135, 175, 215, 255};
    size_t idx = 16;
    for (int r = 0; r < 6; ++r) {
        for (int g = 0; g < 6; ++g) {
            for (int b = 0; b < 6; ++b) {
                p[idx++] = 0xFF000000u | (steps[r] << 16) | (steps[g] << 8) | steps[b];
            }
        }
    }
    for (uint32_t i = 0; i < 24; ++i) {
        uint32_t v = 8u + i * 10u;
        p[idx++] = 0xFF000000u | (v << 16) | (v << 8) | v;
    }
    return p;
}

constexpr auto kXterm256 = build256Palette();

int clampInt(int v, int lo, int hi) {
    return std::max(lo, std::min(hi, v));
}

void appendUtf8(std::string& out, uint16_t u) {
    if (u < 0x80) {
        out.push_back(static_cast<char>(u));
    } else if (u < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (u >> 6)));
        out.push_back(static_cast<char>(0x80 | (u & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xE0 | (u >> 12)));
        out.push_back(static_cast<char>(0x80 | ((u >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (u & 0x3F)));
    }
}

std::string trimCopy(const std::string& s) {
    size_t b = 0;
    while (b < s.size() && static_cast<unsigned char>(s[b]) <= ' ') ++b;
    size_t e = s.size();
    while (e > b && static_cast<unsigned char>(s[e - 1]) <= ' ') --e;
    return s.substr(b, e - b);
}

} // namespace

TermRow::TermRow(int cols)
    : ch(static_cast<size_t>(std::max(0, cols)), ' '),
      fg(static_cast<size_t>(std::max(0, cols)), DEFAULT_FG),
      bg(static_cast<size_t>(std::max(0, cols)), DEFAULT_BG),
      attr(static_cast<size_t>(std::max(0, cols)), 0) {}

void TermRow::clear(uint32_t f, uint32_t b) {
    std::fill(ch.begin(), ch.end(), static_cast<uint16_t>(' '));
    std::fill(fg.begin(), fg.end(), f);
    std::fill(bg.begin(), bg.end(), b);
    std::fill(attr.begin(), attr.end(), uint8_t{0});
}

void TermRow::clearRange(int from, int to, uint32_t f, uint32_t b) {
    int s = std::max(0, from);
    int e = std::min(static_cast<int>(ch.size()), to);
    if (s >= e) return;
    std::fill(ch.begin() + s, ch.begin() + e, static_cast<uint16_t>(' '));
    std::fill(fg.begin() + s, fg.begin() + e, f);
    std::fill(bg.begin() + s, bg.begin() + e, b);
    std::fill(attr.begin() + s, attr.begin() + e, uint8_t{0});
}

TermEngine::TermEngine(int rows, int cols, int maxScrollback)
    : cols_(std::max(2, cols)),
      rows_(std::max(2, rows)),
      maxScrollback_(std::max(0, maxScrollback)),
      screen_(makeScreen(rows_, cols_)),
      altScreen_(makeScreen(rows_, cols_)),
      scrollBottom_(rows_ - 1) {
    seq_.reserve(64);
}

int TermEngine::rows() const { std::lock_guard lock(mu_); return rows_; }
int TermEngine::cols() const { std::lock_guard lock(mu_); return cols_; }
int TermEngine::cursorRow() const { std::lock_guard lock(mu_); return cy_; }
int TermEngine::cursorCol() const { std::lock_guard lock(mu_); return cx_; }
bool TermEngine::cursorVisible() const { std::lock_guard lock(mu_); return cursorVisible_; }
bool TermEngine::appCursorKeys() const { std::lock_guard lock(mu_); return appCursorKeys_; }
bool TermEngine::bracketedPaste() const { std::lock_guard lock(mu_); return bracketedPaste_; }
int TermEngine::scrollbackSize() const {
    std::lock_guard lock(mu_);
    return altActive_ ? 0 : static_cast<int>(scrollback_.size());
}
std::string TermEngine::title() const { std::lock_guard lock(mu_); return title_; }

std::vector<TermRow> TermEngine::makeScreen(int rows, int cols) {
    std::vector<TermRow> s;
    s.reserve(static_cast<size_t>(rows));
    for (int i = 0; i < rows; ++i) s.emplace_back(cols);
    return s;
}

std::vector<TermRow> TermEngine::resizeGrid(const std::vector<TermRow>& old, int newRows, int newCols) {
    auto next = makeScreen(newRows, newCols);
    int copyRows = std::min(static_cast<int>(old.size()), newRows);
    for (int r = 0; r < copyRows; ++r) {
        int copyCols = std::min(static_cast<int>(old[r].ch.size()), newCols);
        std::copy_n(old[r].ch.begin(), copyCols, next[r].ch.begin());
        std::copy_n(old[r].fg.begin(), copyCols, next[r].fg.begin());
        std::copy_n(old[r].bg.begin(), copyCols, next[r].bg.begin());
        std::copy_n(old[r].attr.begin(), copyCols, next[r].attr.begin());
    }
    return next;
}

void TermEngine::resize(int newRows, int newCols) {
    std::lock_guard lock(mu_);
    newRows = std::max(2, newRows);
    newCols = std::max(2, newCols);
    if (newRows == rows_ && newCols == cols_) return;
    screen_ = resizeGrid(screen_, newRows, newCols);
    altScreen_ = resizeGrid(altScreen_, newRows, newCols);
    rows_ = newRows;
    cols_ = newCols;
    scrollTop_ = 0;
    scrollBottom_ = rows_ - 1;
    cx_ = std::min(cx_, cols_ - 1);
    cy_ = std::min(cy_, rows_ - 1);
    wrapNext_ = false;
}

void TermEngine::resetLocked() {
    curFg_ = DEFAULT_FG;
    curBg_ = DEFAULT_BG;
    curAttr_ = 0;
    cx_ = 0;
    cy_ = 0;
    wrapNext_ = false;
    autoWrap_ = true;
    cursorVisible_ = true;
    appCursorKeys_ = false;
    bracketedPaste_ = false;
    scrollTop_ = 0;
    scrollBottom_ = rows_ - 1;
    altActive_ = false;
    screen_ = makeScreen(rows_, cols_);
    altScreen_ = makeScreen(rows_, cols_);
    scrollback_.clear();
    state_ = State::Ground;
    seq_.clear();
}

void TermEngine::reset() {
    std::lock_guard lock(mu_);
    resetLocked();
}

void TermEngine::clearScreenKeepCursor() {
    std::lock_guard lock(mu_);
    for (auto& r : screen_) r.clear(curFg_, curBg_);
    cx_ = 0;
    cy_ = 0;
    wrapNext_ = false;
}

TermEvents TermEngine::appendBytes(const uint8_t* data, size_t len) {
    TermEvents ev;
    if (!data || len == 0) return ev;
    std::lock_guard lock(mu_);
    for (size_t i = 0; i < len; ++i) {
        uint8_t b = data[i];
        if (b < 0x80) {
            utf8Remaining_ = 0;
            processChar(b, ev);
        } else if ((b & 0xE0) == 0xC0) {
            utf8Code_ = b & 0x1F;
            utf8Remaining_ = 1;
        } else if ((b & 0xF0) == 0xE0) {
            utf8Code_ = b & 0x0F;
            utf8Remaining_ = 2;
        } else if ((b & 0xF8) == 0xF0) {
            utf8Code_ = b & 0x07;
            utf8Remaining_ = 3;
        } else if ((b & 0xC0) == 0x80 && utf8Remaining_ > 0) {
            utf8Code_ = (utf8Code_ << 6) | (b & 0x3F);
            --utf8Remaining_;
            if (utf8Remaining_ == 0) {
                if (utf8Code_ <= 0xFFFFu) {
                    processChar(static_cast<uint16_t>(utf8Code_), ev);
                } else if (utf8Code_ <= 0x10FFFFu) {
                    uint32_t cp = utf8Code_ - 0x10000u;
                    processChar(static_cast<uint16_t>(0xD800u + (cp >> 10)), ev);
                    processChar(static_cast<uint16_t>(0xDC00u + (cp & 0x3FFu)), ev);
                } else {
                    processChar(0xFFFDu, ev);
                }
            }
        } else {
            utf8Remaining_ = 0;
            processChar(0xFFFDu, ev);
        }
    }
    return ev;
}

int TermEngine::readLine(int scrollOffsetFromBottom, int screenRow,
                         uint16_t* outCh, uint32_t* outFg, uint32_t* outBg,
                         uint8_t* outAttr, int maxCols) const {
    if (!outCh || !outFg || !outBg || !outAttr || maxCols <= 0) return 0;
    std::lock_guard lock(mu_);
    const TermRow* row = nullptr;
    if (altActive_ || scrollOffsetFromBottom <= 0) {
        if (screenRow >= 0 && screenRow < rows_) row = &screen_[screenRow];
    } else {
        int totalHist = static_cast<int>(scrollback_.size());
        int virtualIndex = totalHist - scrollOffsetFromBottom + screenRow;
        if (virtualIndex >= totalHist) {
            int s = virtualIndex - totalHist;
            if (s >= 0 && s < rows_) row = &screen_[s];
        } else if (virtualIndex >= 0) {
            // O(1) random access into std::deque.
            row = &scrollback_[static_cast<size_t>(virtualIndex)];
        }
    }
    if (!row) return 0;
    int n = std::min(maxCols, static_cast<int>(row->ch.size()));
    std::copy_n(row->ch.begin(), n, outCh);
    std::copy_n(row->fg.begin(), n, outFg);
    std::copy_n(row->bg.begin(), n, outBg);
    std::copy_n(row->attr.begin(), n, outAttr);
    return n;
}

void TermEngine::processChar(uint16_t c, TermEvents& ev) {
    switch (state_) {
        case State::Ground:
            handleGround(c);
            break;
        case State::Esc:
            handleEsc(c);
            break;
        case State::Charset:
            state_ = State::Ground;
            break;
        case State::Csi:
            if (c == 0x18 || c == 0x1A) {
                state_ = State::Ground;
            } else if (c >= 0x40 && c <= 0x7E) {
                dispatchCsi(seq_, c, ev);
                seq_.clear();
                state_ = State::Ground;
            } else if (seq_.size() < 128 && c < 0x80) {
                seq_.push_back(static_cast<char>(c));
            }
            break;
        case State::Osc:
            if (c == 0x07) {
                dispatchOsc(seq_, ev);
                seq_.clear();
                state_ = State::Ground;
            } else if (c == 0x1B) {
                state_ = State::OscEsc;
            } else if (seq_.size() < 512) {
                appendUtf8(seq_, c);
            }
            break;
        case State::OscEsc:
            if (c == '\\') {
                dispatchOsc(seq_, ev);
                seq_.clear();
                state_ = State::Ground;
            } else {
                seq_.push_back('\x1B');
                appendUtf8(seq_, c);
                state_ = State::Osc;
            }
            break;
    }
}

void TermEngine::handleGround(uint16_t c) {
    switch (c) {
        case 0x00:
        case 0x07: // BEL
        case 0x0E: // SO
        case 0x0F: // SI
            return;
        case 0x08: // BS
            wrapNext_ = false;
            if (cx_ > 0) --cx_;
            return;
        case 0x09: // TAB
            wrapNext_ = false;
            cx_ = std::min(cols_ - 1, ((cx_ / 8) + 1) * 8);
            return;
        case 0x0A: // LF
        case 0x0B: // VT
        case 0x0C: // FF
            lineFeed();
            return;
        case 0x0D: // CR
            cx_ = 0;
            wrapNext_ = false;
            return;
        case 0x1B: // ESC
            seq_.clear();
            state_ = State::Esc;
            return;
        default:
            if (c < 0x20) return;
            putChar(c);
    }
}

void TermEngine::handleEsc(uint16_t c) {
    switch (c) {
        case '[':
            seq_.clear();
            state_ = State::Csi;
            break;
        case ']':
            seq_.clear();
            state_ = State::Osc;
            break;
        case '(':
        case ')':
        case '*':
        case '+':
            state_ = State::Charset;
            break;
        case '7':
            saveCursor();
            state_ = State::Ground;
            break;
        case '8':
            restoreCursor();
            state_ = State::Ground;
            break;
        case 'D':
            lineFeed();
            state_ = State::Ground;
            break;
        case 'E':
            cx_ = 0;
            lineFeed();
            state_ = State::Ground;
            break;
        case 'M':
            reverseIndex();
            state_ = State::Ground;
            break;
        case 'c':
            resetLocked();
            break;
        default:
            state_ = State::Ground;
            break;
    }
}

void TermEngine::putChar(uint16_t c) {
    if (wrapNext_) {
        if (autoWrap_) {
            cx_ = 0;
            lineFeed();
        }
        wrapNext_ = false;
    }
    TermRow& r = screen_[cy_];
    r.ch[cx_] = c;
    r.fg[cx_] = curFg_;
    r.bg[cx_] = curBg_;
    r.attr[cx_] = curAttr_;
    if (cx_ == cols_ - 1) {
        if (autoWrap_) wrapNext_ = true;
    } else {
        ++cx_;
    }
}

void TermEngine::lineFeed() {
    wrapNext_ = false;
    if (cy_ == scrollBottom_) {
        scrollUp(scrollTop_, scrollBottom_, 1, !altActive_ && scrollTop_ == 0);
    } else if (cy_ < rows_ - 1) {
        ++cy_;
    }
}

void TermEngine::reverseIndex() {
    wrapNext_ = false;
    if (cy_ == scrollTop_) {
        scrollDown(scrollTop_, scrollBottom_, 1);
    } else if (cy_ > 0) {
        --cy_;
    }
}

void TermEngine::scrollUp(int top, int bottom, int count, bool recordHistory) {
    count = clampInt(count, 1, bottom - top + 1);
    for (int i = 0; i < count; ++i) {
        if (recordHistory && maxScrollback_ > 0) {
            scrollback_.push_back(screen_[top]);
            while (static_cast<int>(scrollback_.size()) > maxScrollback_) {
                scrollback_.pop_front();
            }
        }
        for (int r = top; r < bottom; ++r) screen_[r] = std::move(screen_[r + 1]);
        screen_[bottom] = TermRow(cols_);
        screen_[bottom].clear(DEFAULT_FG, curBg_);
    }
}

void TermEngine::scrollDown(int top, int bottom, int count) {
    count = clampInt(count, 1, bottom - top + 1);
    for (int i = 0; i < count; ++i) {
        for (int r = bottom; r > top; --r) screen_[r] = std::move(screen_[r - 1]);
        screen_[top] = TermRow(cols_);
        screen_[top].clear(DEFAULT_FG, curBg_);
    }
}

void TermEngine::saveCursor() {
    savedCx_ = cx_;
    savedCy_ = cy_;
    savedFg_ = curFg_;
    savedBg_ = curBg_;
    savedAttr_ = curAttr_;
}

void TermEngine::restoreCursor() {
    cx_ = clampInt(savedCx_, 0, cols_ - 1);
    cy_ = clampInt(savedCy_, 0, rows_ - 1);
    curFg_ = savedFg_;
    curBg_ = savedBg_;
    curAttr_ = savedAttr_;
    wrapNext_ = false;
}

void TermEngine::dispatchOsc(const std::string& body, TermEvents& ev) {
    size_t semi = body.find(';');
    if (semi == std::string::npos || semi == 0) return;
    std::string code = body.substr(0, semi);
    if (code == "0" || code == "2") {
        std::string val = trimCopy(body.substr(semi + 1));
        title_ = val.empty() ? "Kali" : val;
        ev.titles.push_back(title_);
    }
}

void TermEngine::dispatchCsi(const std::string& body, uint16_t finalCh, TermEvents& ev) {
    bool priv = !body.empty() && body[0] == '?';
    std::string_view raw = priv ? std::string_view(body).substr(1) : std::string_view(body);
    if (!raw.empty() && (raw[0] == '>' || raw[0] == '<' || raw[0] == '=')) {
        raw.remove_prefix(1);
    }
    auto params = parseParams(std::string(raw));
    switch (finalCh) {
        case 'A': cy_ = std::max(0, cy_ - paramArg(params, 0, 1)); wrapNext_ = false; break;
        case 'B': cy_ = std::min(rows_ - 1, cy_ + paramArg(params, 0, 1)); wrapNext_ = false; break;
        case 'C': cx_ = std::min(cols_ - 1, cx_ + paramArg(params, 0, 1)); wrapNext_ = false; break;
        case 'D': cx_ = std::max(0, cx_ - paramArg(params, 0, 1)); wrapNext_ = false; break;
        case 'E': cy_ = std::min(rows_ - 1, cy_ + paramArg(params, 0, 1)); cx_ = 0; wrapNext_ = false; break;
        case 'F': cy_ = std::max(0, cy_ - paramArg(params, 0, 1)); cx_ = 0; wrapNext_ = false; break;
        case 'G': cx_ = clampInt(paramArg(params, 0, 1) - 1, 0, cols_ - 1); wrapNext_ = false; break;
        case 'H':
        case 'f':
            cy_ = clampInt(paramArg(params, 0, 1) - 1, 0, rows_ - 1);
            cx_ = clampInt(paramArg(params, 1, 1) - 1, 0, cols_ - 1);
            wrapNext_ = false;
            break;
        case 'd': cy_ = clampInt(paramArg(params, 0, 1) - 1, 0, rows_ - 1); wrapNext_ = false; break;
        case 'J': eraseDisplay(paramArg(params, 0, 0)); break;
        case 'K': eraseLine(paramArg(params, 0, 0)); break;
        case 'L':
            if (cy_ >= scrollTop_ && cy_ <= scrollBottom_) scrollDown(cy_, scrollBottom_, paramArg(params, 0, 1));
            break;
        case 'M':
            if (cy_ >= scrollTop_ && cy_ <= scrollBottom_) scrollUp(cy_, scrollBottom_, paramArg(params, 0, 1), false);
            break;
        case 'P': deleteChars(paramArg(params, 0, 1)); break;
        case '@': insertChars(paramArg(params, 0, 1)); break;
        case 'X': screen_[cy_].clearRange(cx_, cx_ + paramArg(params, 0, 1), curFg_, curBg_); break;
        case 'S': scrollUp(scrollTop_, scrollBottom_, paramArg(params, 0, 1), !altActive_ && scrollTop_ == 0); break;
        case 'T': scrollDown(scrollTop_, scrollBottom_, paramArg(params, 0, 1)); break;
        case 'r': {
            int t = clampInt(paramArg(params, 0, 1) - 1, 0, rows_ - 1);
            int b = clampInt(paramArg(params, 1, rows_) - 1, 0, rows_ - 1);
            if (t < b) {
                scrollTop_ = t;
                scrollBottom_ = b;
                cx_ = 0;
                cy_ = 0;
                wrapNext_ = false;
            }
            break;
        }
        case 'm': applySgr(params); break;
        case 'h':
        case 'l':
            if (priv) setDecPrivateMode(params, finalCh == 'h');
            break;
        case 's': saveCursor(); break;
        case 'u': restoreCursor(); break;
        case 'n': {
            int mode = paramArg(params, 0, 0);
            if (mode == 6) {
                ev.replies.push_back("\x1B[" + std::to_string(cy_ + 1) + ";" + std::to_string(cx_ + 1) + "R");
            } else if (mode == 5) {
                ev.replies.emplace_back("\x1B[0n");
            }
            break;
        }
        case 'c':
            ev.replies.emplace_back("\x1B[?62;c");
            break;
        default:
            break;
    }
}

void TermEngine::setDecPrivateMode(const std::vector<int>& params, bool enable) {
    for (int p : params) {
        switch (p) {
            case 1: appCursorKeys_ = enable; break;
            case 7: autoWrap_ = enable; break;
            case 25: cursorVisible_ = enable; break;
            case 47:
            case 1047:
            case 1049:
                if (enable && !altActive_) {
                    if (p == 1049) saveCursor();
                    std::swap(screen_, altScreen_);
                    altActive_ = true;
                    for (auto& r : screen_) r.clear(DEFAULT_FG, DEFAULT_BG);
                    scrollTop_ = 0;
                    scrollBottom_ = rows_ - 1;
                } else if (!enable && altActive_) {
                    std::swap(screen_, altScreen_);
                    altActive_ = false;
                    if (p == 1049) restoreCursor();
                    scrollTop_ = 0;
                    scrollBottom_ = rows_ - 1;
                }
                break;
            case 2004: bracketedPaste_ = enable; break;
            default: break;
        }
    }
}

void TermEngine::eraseDisplay(int mode) {
    if (mode == 0) {
        screen_[cy_].clearRange(cx_, cols_, curFg_, curBg_);
        for (int r = cy_ + 1; r < rows_; ++r) screen_[r].clear(curFg_, curBg_);
    } else if (mode == 1) {
        for (int r = 0; r < cy_; ++r) screen_[r].clear(curFg_, curBg_);
        screen_[cy_].clearRange(0, cx_ + 1, curFg_, curBg_);
    } else if (mode == 2) {
        for (auto& r : screen_) r.clear(curFg_, curBg_);
    } else if (mode == 3) {
        for (auto& r : screen_) r.clear(curFg_, curBg_);
        scrollback_.clear();
    }
}

void TermEngine::eraseLine(int mode) {
    if (mode == 0) screen_[cy_].clearRange(cx_, cols_, curFg_, curBg_);
    else if (mode == 1) screen_[cy_].clearRange(0, cx_ + 1, curFg_, curBg_);
    else if (mode == 2) screen_[cy_].clear(curFg_, curBg_);
}

void TermEngine::deleteChars(int n) {
    TermRow& r = screen_[cy_];
    n = std::min(n, cols_ - cx_);
    int move = cols_ - cx_ - n;
    if (move > 0) {
        std::move(r.ch.begin() + cx_ + n, r.ch.begin() + cx_ + n + move, r.ch.begin() + cx_);
        std::move(r.fg.begin() + cx_ + n, r.fg.begin() + cx_ + n + move, r.fg.begin() + cx_);
        std::move(r.bg.begin() + cx_ + n, r.bg.begin() + cx_ + n + move, r.bg.begin() + cx_);
        std::move(r.attr.begin() + cx_ + n, r.attr.begin() + cx_ + n + move, r.attr.begin() + cx_);
    }
    r.clearRange(cols_ - n, cols_, curFg_, curBg_);
}

void TermEngine::insertChars(int n) {
    TermRow& r = screen_[cy_];
    n = std::min(n, cols_ - cx_);
    int move = cols_ - cx_ - n;
    if (move > 0) {
        std::move_backward(r.ch.begin() + cx_, r.ch.begin() + cx_ + move, r.ch.begin() + cx_ + n + move);
        std::move_backward(r.fg.begin() + cx_, r.fg.begin() + cx_ + move, r.fg.begin() + cx_ + n + move);
        std::move_backward(r.bg.begin() + cx_, r.bg.begin() + cx_ + move, r.bg.begin() + cx_ + n + move);
        std::move_backward(r.attr.begin() + cx_, r.attr.begin() + cx_ + move, r.attr.begin() + cx_ + n + move);
    }
    r.clearRange(cx_, cx_ + n, curFg_, curBg_);
}

void TermEngine::applySgr(const std::vector<int>& params) {
    if (params.empty()) {
        curFg_ = DEFAULT_FG;
        curBg_ = DEFAULT_BG;
        curAttr_ = 0;
        return;
    }
    for (size_t i = 0; i < params.size(); ++i) {
        int p = params[i];
        if (p == 0) {
            curFg_ = DEFAULT_FG;
            curBg_ = DEFAULT_BG;
            curAttr_ = 0;
        } else if (p == 1) curAttr_ |= ATTR_BOLD;
        else if (p == 2) curAttr_ |= ATTR_DIM;
        else if (p == 3) curAttr_ |= ATTR_ITALIC;
        else if (p == 4) curAttr_ |= ATTR_UNDERLINE;
        else if (p == 7) curAttr_ |= ATTR_INVERSE;
        else if (p == 9) curAttr_ |= ATTR_STRIKE;
        else if (p == 22) curAttr_ &= static_cast<uint8_t>(~(ATTR_BOLD | ATTR_DIM));
        else if (p == 23) curAttr_ &= static_cast<uint8_t>(~ATTR_ITALIC);
        else if (p == 24) curAttr_ &= static_cast<uint8_t>(~ATTR_UNDERLINE);
        else if (p == 27) curAttr_ &= static_cast<uint8_t>(~ATTR_INVERSE);
        else if (p == 29) curAttr_ &= static_cast<uint8_t>(~ATTR_STRIKE);
        else if (p >= 30 && p <= 37) curFg_ = kPalette16[p - 30];
        else if (p == 39) curFg_ = DEFAULT_FG;
        else if (p >= 40 && p <= 47) curBg_ = kPalette16[p - 40];
        else if (p == 49) curBg_ = DEFAULT_BG;
        else if (p >= 90 && p <= 97) curFg_ = kPalette16[8 + (p - 90)];
        else if (p >= 100 && p <= 107) curBg_ = kPalette16[8 + (p - 100)];
        else if ((p == 38 || p == 48) && i + 1 < params.size()) {
            int mode = params[++i];
            bool ok = false;
            uint32_t color = 0;
            if (mode == 5 && i + 1 < params.size()) {
                int idx = clampInt(params[++i], 0, 255);
                color = kXterm256[idx];
                ok = true;
            } else if (mode == 2 && i + 3 < params.size()) {
                uint32_t r = static_cast<uint32_t>(clampInt(params[++i], 0, 255));
                uint32_t g = static_cast<uint32_t>(clampInt(params[++i], 0, 255));
                uint32_t b = static_cast<uint32_t>(clampInt(params[++i], 0, 255));
                color = 0xFF000000u | (r << 16) | (g << 8) | b;
                ok = true;
            }
            if (ok) {
                if (p == 38) curFg_ = color;
                else curBg_ = color;
            }
        }
    }
}

std::string TermEngine::joinRows(const std::vector<const TermRow*>& list) {
    std::string out;
    for (const TermRow* r : list) {
        size_t e = r->ch.size();
        while (e > 0 && r->ch[e - 1] == ' ') --e;
        for (size_t i = 0; i < e; ++i) appendUtf8(out, r->ch[i]);
        out.push_back('\n');
    }
    while (!out.empty() && out.back() == '\n') out.pop_back();
    return out;
}

std::string TermEngine::visibleText() const {
    std::lock_guard lock(mu_);
    std::vector<const TermRow*> list;
    list.reserve(screen_.size());
    for (const auto& r : screen_) list.push_back(&r);
    return joinRows(list);
}

std::string TermEngine::allText() const {
    std::lock_guard lock(mu_);
    std::vector<const TermRow*> list;
    list.reserve(scrollback_.size() + screen_.size());
    for (const auto& r : scrollback_) list.push_back(&r);
    for (const auto& r : screen_) list.push_back(&r);
    return joinRows(list);
}

std::vector<int> TermEngine::parseParams(const std::string& raw) {
    if (raw.empty()) return {};
    std::vector<int> out;
    size_t pos = 0;
    while (pos <= raw.size()) {
        size_t semi = raw.find(';', pos);
        size_t end = (semi == std::string::npos) ? raw.size() : semi;
        size_t s = pos;
        while (s < end && raw[s] == ' ') ++s;
        size_t e = end;
        while (e > s && raw[e - 1] == ' ') --e;
        int val = 0;
        if (s < e) {
            auto res = std::from_chars(raw.data() + s, raw.data() + e, val);
            if (res.ec != std::errc{} || res.ptr != raw.data() + e) val = 0;
        }
        out.push_back(val);
        if (semi == std::string::npos) break;
        pos = semi + 1;
    }
    return out;
}

int TermEngine::paramArg(const std::vector<int>& params, size_t idx, int def) {
    if (idx >= params.size() || params[idx] <= 0) return def;
    return params[idx];
}

} // namespace kalibox
