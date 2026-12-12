#!/usr/bin/env python3
"""Builds app/src/main/assets/themes/themes.tsv, the terminal themes the app offers.

The themes are the set Ghostty-based apps bundle through libghostty-spm (github.com/Lakr233/libghostty-spm,
Sources/GhosttyTheme/Themes/*.swift), whose color data comes from iTerm2-Color-Schemes
(github.com/mbadolato/iTerm2-Color-Schemes, MIT). One line per theme, sorted by name:

    name <TAB> background <TAB> foreground <TAB> cursor <TAB> selection <TAB> 16 palette colors, comma-separated

usage: gen-themes.py PATH/TO/GhosttyTheme/Themes
"""
import pathlib
import re
import sys

ENTRY = re.compile(r'GhosttyThemeDefinition\(\s*name: "([^"]+)",(.*?)\n\s*\)', re.S)


def field(body, name, default=""):
    m = re.search(name + r': "([0-9a-fA-F]{6})"', body)
    return m.group(1).lower() if m else default


def main():
    src = pathlib.Path(sys.argv[1])
    themes = {}
    for f in sorted(src.glob("Themes_*.swift")):
        for name, body in ENTRY.findall(f.read_text()):
            bg, fg = field(body, "background"), field(body, "foreground")
            pal = dict((int(i), c.lower()) for i, c in re.findall(r'(\d+): "([0-9a-fA-F]{6})"', body))
            if not bg or not fg or len(pal) < 16:
                continue
            themes[name] = "\t".join([name, bg, fg, field(body, "cursorColor", fg),
                                      field(body, "selectionBackground", fg), ",".join(pal[i] for i in range(16))])
    out = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/themes/themes.tsv"
    out.write_text("".join(themes[k] + "\n" for k in sorted(themes, key=str.casefold)))
    print(len(themes), "themes ->", out)


if __name__ == "__main__":
    main()
