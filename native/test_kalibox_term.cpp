#include "kalibox_term.hpp"

#include <cassert>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <string>
#include <vector>

using namespace kalibox;

static TermEvents feed(TermEngine& t, const std::string& s) {
    return t.appendBytes(reinterpret_cast<const uint8_t*>(s.data()), s.size());
}

int main() {
    TermEngine t(5, 10, 20);

    // 1. OSC title
    auto ev = feed(t, "\x1B]2;Kali Root\x07");
    assert(ev.titles.size() == 1 && ev.titles[0] == "Kali Root");
    assert(t.title() == "Kali Root");

    // 2. Truecolor + 256-color + bold + inverse
    feed(t, "\x1B[1;38;2;18;52;86;48;5;196mA\x1B[0m");
    std::vector<uint16_t> ch(10);
    std::vector<uint32_t> fg(10), bg(10);
    std::vector<uint8_t> attr(10);
    assert(t.readLine(0, 0, ch.data(), fg.data(), bg.data(), attr.data(), 10) == 10);
    assert(ch[0] == 'A');
    assert(fg[0] == 0xFF123456u);
    assert(bg[0] == 0xFFFF0000u); // xterm index 196 = (255,0,0)
    assert((attr[0] & ATTR_BOLD) != 0);

    // 3. Split UTF-8 (é = C3 A9) across two appendBytes calls
    const uint8_t p1[] = {0xC3};
    const uint8_t p2[] = {0xA9};
    t.appendBytes(p1, 1);
    t.appendBytes(p2, 1);
    assert(t.readLine(0, 0, ch.data(), fg.data(), bg.data(), attr.data(), 10) == 10);
    assert(ch[1] == 0x00E9u);

    // 4. DSR cursor query reply
    feed(t, "\x1B[3;4H");
    ev = feed(t, "\x1B[6n");
    assert(ev.replies.size() == 1 && ev.replies[0] == "\x1B[3;4R");

    // 5. Scrollback (O(1) deque read)
    t.reset();
    for (int i = 0; i < 8; ++i) feed(t, "L" + std::to_string(i) + "\r\n");
    assert(t.scrollbackSize() == 4);
    assert(t.readLine(4, 0, ch.data(), fg.data(), bg.data(), attr.data(), 10) == 10);
    assert(ch[0] == 'L' && ch[1] == '0');
    assert(t.allText().find("L0\nL1\nL2\nL3\nL4\nL5\nL6\nL7") == 0);

    // 6. Alternate screen preserves main screen
    feed(t, "\x1B[?1049hALT\x1B[?1049l");
    assert(t.visibleText().find("ALT") == std::string::npos);
    assert(t.scrollbackSize() == 4);

    std::cout << "PASS: kalibox_term C++20 engine unit tests\n";
    return 0;
}
