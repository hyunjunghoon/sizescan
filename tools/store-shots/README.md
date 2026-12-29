# Store screenshot builder

Puts the rendered app frames (branch `store-shots-out`, made by the "Store screenshots" workflow)
under a two-line headline. Output: 1080x1920 PNG, six per language.

1. Fetch the frames: `git archive origin/store-shots-out | tar x -C frames29`
2. `python build_en.py` makes the English default set, `python build_i18n.py [lang ...]` the localized ones.
   Paths at the top of both scripts point to the working folder; change them first.
3. Headlines are in `texts.py` (play language code -> frame prefix, font key, six rows).

Needs Playwright (Chromium), Inter / Inter Display, Noto Sans CJK, and the
`@fontsource/noto-sans-<script>` packages for Indic, Thai and Arabic scripts.

Used in the Play listing from 2026-12-29 (app 1.2.0): default English + hi-IN, id, ko-KR, ja-JP,
es-419, es-ES, pt-BR, de-DE, fr-FR, zh-TW, tr-TR.
