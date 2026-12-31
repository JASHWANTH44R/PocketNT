# Contributing

1. Follow the rules in [AGENTS.md](AGENTS.md):
   - Never use the Android emulator; test on a real device via `adb`.
   - Do not modify device settings (such as Stay awake).
   - Never include the digit `4` in any version name or version code.
2. Keep `scripts/check_tree.py`, `bash -n scripts/*.sh`, `python3 -m compileall scripts`, and `./scripts/build_apk.sh` passing.
3. Preserve GPL-3.0 notices and PocketNT attribution per [ADDITIONAL-TERMS.md](ADDITIONAL-TERMS.md).
